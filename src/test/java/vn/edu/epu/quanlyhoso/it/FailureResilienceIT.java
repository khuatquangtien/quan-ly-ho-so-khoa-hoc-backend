package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.search.config.LuceneIndexStartupVerifier;

/**
 * Kiểm thử khi hạ tầng gặp sự cố (Redis, MySQL, thư mục lưu tệp) và khả năng tự phục hồi
 * của chỉ mục Lucene khi bị xóa, hỏng hoặc lệch dữ liệu so với MySQL.
 */
class FailureResilienceIT extends MySqlIntegrationTestBase {

    @Autowired
    private LuceneIndexStartupVerifier startupVerifier;

    @AfterEach
    void restoreInfrastructure() throws Exception {
        if (Files.isRegularFile(UPLOAD_DIR)) {
            Files.delete(UPLOAD_DIR);
        }
        Files.createDirectories(UPLOAD_DIR);
        unpauseMySqlIfNeeded();
    }

    // ===================== Redis =====================

    @Test
    void dashboardStillWorksWhenRedisIsDown() throws Exception {
        // Redis được cấu hình trỏ tới cổng không có dịch vụ (xem MySqlIntegrationTestBase).
        TestUser lecturer = createLecturer("giang_vien");

        mockMvc.perform(as(lecturer, get("/api/dashboard"))).andExpect(status().isOk());
        mockMvc.perform(as(lecturer, get("/api/dashboard"))).andExpect(status().isOk());
        mockMvc.perform(as(admin, get("/api/dashboard"))).andExpect(status().isOk());
    }

    // ===================== Thư mục lưu tệp =====================

    @Test
    void uploadFailsCleanlyWhenStorageDirectoryIsUnavailableAndRecoversAfterwards() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai luu tru");
        // Thư mục upload bị mất và bị thay bằng một tệp thường -> không thể ghi tệp.
        deleteChildren(UPLOAD_DIR);
        Files.deleteIfExists(UPLOAD_DIR);
        Files.writeString(UPLOAD_DIR, "khong phai thu muc");

        mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nội dung")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Cannot save file to server"));
        assertThat(attachmentRows()).as("Không được tạo bản ghi trỏ tới tệp không tồn tại").isZero();

        // Khôi phục thư mục -> hệ thống hoạt động lại bình thường
        Files.delete(UPLOAD_DIR);
        Files.createDirectories(UPLOAD_DIR);
        mockMvc.perform(uploadRequest(owner, project.getId(), docx("b.docx", "Nội dung"))).andExpect(status().isOk());
        assertThat(attachmentRows()).isEqualTo(1);
    }

    // ===================== MySQL =====================

    @Test
    void requestsReturn503WhileMySqlIsDownAndSystemRecoversAfterRestart() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai mat ket noi");

        MYSQL.getDockerClient().pauseContainerCmd(MYSQL.getContainerId()).exec();
        try {
            mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nội dung")))
                    .andExpect(status().isServiceUnavailable());
            mockMvc.perform(adminSearch("luoi dien")).andExpect(status().isServiceUnavailable());
            assertThat(storedFiles()).as("Không có tệp rác khi MySQL sự cố").isEmpty();
        } finally {
            unpauseMySqlIfNeeded();
        }

        // Sau khi MySQL hoạt động lại, hệ thống tự phục hồi mà không cần khởi động lại ứng dụng.
        int status = 0;
        for (int attempt = 0; attempt < 5 && status != 200; attempt++) {
            status = mockMvc.perform(uploadRequest(owner, project.getId(), docx("b.docx", "Nội dung")))
                    .andReturn().getResponse().getStatus();
        }
        assertThat(status).isEqualTo(200);
        assertThat(attachmentRows()).isEqualTo(1);
    }

    // ===================== Tự phục hồi chỉ mục Lucene =====================

    @Test
    void searchRebuildsIndexAutomaticallyWhenIndexDirectoryIsDeleted() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai mat chi muc");
        uploadOk(owner, project, "Nghiên cứu năng lượng geothermal");

        deleteChildren(INDEX_DIR);
        Files.deleteIfExists(INDEX_DIR);

        // Từ khóa chỉ có trong tệp đính kèm: MySQL fallback không tìm được, nên tìm thấy = Lucene đã tự dựng lại.
        mockMvc.perform(adminSearch("geothermal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(project.getId())));
        assertThat(Files.isDirectory(INDEX_DIR)).isTrue();
    }

    @Test
    void searchRebuildsIndexAutomaticallyWhenIndexFilesAreCorrupted() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai chi muc hong");
        uploadOk(owner, project, "Nghiên cứu superconductor");

        try (Stream<Path> files = Files.list(INDEX_DIR)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                if (!file.getFileName().toString().equals("write.lock")) {
                    Files.write(file, "rac rac rac".getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        assertThat(luceneSearch("superconductor")).containsExactly(project.getId());
        mockMvc.perform(adminSearch("superconductor"))
                .andExpect(jsonPath("$[*].id", hasItem(project.getId())));
    }

    @Test
    void updatingOneProjectWhenIndexIsMissingRebuildsWholeIndexInsteadOfIndexingOnlyThatProject() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project projectA = createProject(owner, "De tai photovoltaic");
        Project projectB = createProject(owner, "De tai hydropower");

        deleteChildren(INDEX_DIR);
        Files.deleteIfExists(INDEX_DIR);
        uploadOk(owner, projectA, "Bổ sung tài liệu");

        // Nếu chỉ thêm tài liệu của A vào chỉ mục mới, B sẽ "biến mất" khỏi kết quả mà không báo lỗi.
        assertThat(luceneSearch("hydropower")).containsExactly(projectB.getId());
        assertThat(luceneSearch("photovoltaic")).containsExactly(projectA.getId());
    }

    @Test
    void startupVerifierRebuildsMissingOrOutOfSyncIndex() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        createProject(owner, "De tai co san");

        // Đề tài được ghi thẳng vào MySQL (ví dụ khôi phục từ bản sao lưu) mà chưa có trong chỉ mục.
        Project restored = new Project();
        restored.setTitle("De tai blockchain khoi phuc");
        restored.setFaculty("Công nghệ Thông tin");
        restored.setEstimatedBudget(new java.math.BigDecimal("1000000"));
        restored.setStatus(vn.edu.epu.quanlyhoso.project.enums.ProjectStatus.PENDING);
        restored.setLeader(owner.lecturer());
        restored = projectRepository.save(restored);
        assertThat(luceneSearch("blockchain")).isEmpty();

        startupVerifier.verifyIndexOnStartup();
        assertThat(luceneSearch("blockchain")).containsExactly(restored.getId());
        assertThat(projectSearchIndexService.verifyAndRepairIndex()).as("Chỉ mục đã khớp thì không dựng lại").isFalse();

        deleteChildren(INDEX_DIR);
        Files.deleteIfExists(INDEX_DIR);
        startupVerifier.verifyIndexOnStartup();
        assertThat(luceneSearch("blockchain")).containsExactly(restored.getId());
        assertThat(List.of(INDEX_DIR.toFile().list())).isNotEmpty();
    }

    private void uploadOk(TestUser owner, Project project, String content) throws Exception {
        mockMvc.perform(uploadRequest(owner, project.getId(), docx("tep.docx", content))).andExpect(status().isOk());
    }

    private static void unpauseMySqlIfNeeded() {
        Boolean paused = MYSQL.getDockerClient().inspectContainerCmd(MYSQL.getContainerId())
                .exec().getState().getPaused();
        if (Boolean.TRUE.equals(paused)) {
            MYSQL.getDockerClient().unpauseContainerCmd(MYSQL.getContainerId()).exec();
        }
    }
}
