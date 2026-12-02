package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;
import vn.edu.epu.quanlyhoso.project.entity.Project;

/**
 * Kiểm thử tích hợp toàn chuỗi qua API upload thật:
 * HTTP → Spring Security (JWT) → AttachmentService → hệ thống tệp → MySQL → Apache Tika → Apache Lucene,
 * và phân quyền trên tài nguyên tệp đính kèm với dữ liệu thật trong MySQL.
 */
class AttachmentPipelineIT extends MySqlIntegrationTestBase {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void uploadThroughHttpStoresFilePersistsRowExtractsTextAndMakesContentSearchable() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai luoi dien");

        String body = mockMvc.perform(uploadRequest(owner, project.getId(), docx("thuyet-minh.docx",
                        "Nghiên cứu giám sát trạm biến áp bằng cảm biến IoT.",
                        "Phân tích dữ liệu photovoltaic tại Đại học Điện lực.")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extractionStatus").value("SUCCESS"))
                .andReturn().getResponse().getContentAsString();
        long attachmentId = objectMapper.readTree(body).get("id").asLong();

        // Hệ thống tệp: tệp được lưu trong thư mục upload
        assertThat(storedFiles()).hasSize(1);

        // MySQL: bản ghi có nội dung trích xuất và trạng thái
        Attachment row = attachmentRepository.findById(attachmentId).orElseThrow();
        assertThat(row.getExtractionStatus()).isEqualTo(ExtractionStatus.SUCCESS);
        assertThat(row.getExtractedText()).contains("trạm biến áp");
        assertThat(Files.exists(Path.of(row.getFilePath()))).isTrue();

        // Lucene: tìm bằng từ khóa không dấu CHỈ có trong tệp đính kèm, qua API quản trị
        mockMvc.perform(adminSearch("tram bien ap"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(project.getId())));
        assertThat(luceneSearch("photovoltaic")).containsExactly(project.getId());

        // API xem nội dung trích xuất
        mockMvc.perform(as(owner, get("/api/attachments/{id}/extracted-text", attachmentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.extractionStatus").value("SUCCESS"))
                .andExpect(jsonPath("$.characterCount").isNumber());
    }

    @Test
    void deleteThroughHttpRemovesRowFileAndSearchIndexEntry() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai xoa tep");
        long attachmentId = upload(owner, project, docx("a.docx", "Hệ thống hydropower thông minh"));
        assertThat(luceneSearch("hydropower")).containsExactly(project.getId());

        mockMvc.perform(as(owner, delete("/api/attachments/{id}", attachmentId)))
                .andExpect(status().isNoContent());

        assertThat(attachmentRows()).isZero();
        assertThat(storedFiles()).isEmpty();
        assertThat(luceneSearch("hydropower")).isEmpty();
        mockMvc.perform(adminSearch("hydropower"))
                .andExpect(jsonPath("$[*].id", not(hasItem(project.getId()))));
    }

    @Test
    void lecturerCannotReadListDownloadOrDeleteAttachmentsOfAnotherProject() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        TestUser stranger = createLecturer("giang_vien_khac");
        Project project = createProject(owner, "De tai bi mat");
        long attachmentId = upload(owner, project, docx("bi-mat.docx", "Nội dung nhạy cảm"));

        mockMvc.perform(as(stranger, get("/api/attachments/{id}", attachmentId))).andExpect(status().isForbidden());
        mockMvc.perform(as(stranger, get("/api/attachments/{id}/download", attachmentId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(stranger, get("/api/attachments/{id}/extracted-text", attachmentId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(stranger, get("/api/attachments/projects/{id}", project.getId())))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(stranger, delete("/api/attachments/{id}", attachmentId)))
                .andExpect(status().isForbidden());
        mockMvc.perform(uploadRequest(stranger, project.getId(), docx("chen.docx", "chen tep")))
                .andExpect(status().isForbidden());

        // Không có gì bị thay đổi
        assertThat(attachmentRows()).isEqualTo(1);
        assertThat(storedFiles()).hasSize(1);
    }

    @Test
    void ownerAndAdminCanAccessAndAnonymousIsRejected() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai cong khai noi bo");
        long attachmentId = upload(owner, project, docx("a.docx", "Nội dung"));

        mockMvc.perform(as(owner, get("/api/attachments/{id}/download", attachmentId))).andExpect(status().isOk());
        mockMvc.perform(as(admin, get("/api/attachments/{id}", attachmentId))).andExpect(status().isOk());
        JsonNode list = objectMapper.readTree(mockMvc.perform(
                        as(owner, get("/api/attachments/projects/{id}", project.getId())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(list).hasSize(1);
        assertThat(list.get(0).has("filePath")).as("Không lộ đường dẫn tệp trên máy chủ").isFalse();
        assertThat(list.get(0).has("extractedText")).as("Không trả nội dung dài trong danh sách").isFalse();

        mockMvc.perform(get("/api/attachments/{id}", attachmentId)).andExpect(status().isForbidden());
    }

    @Test
    void corruptedUploadIsRejectedWithoutLeavingFileOrRow() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai tep hong");
        MockMultipartFile corrupt = new MockMultipartFile("file", "hong.pdf", "application/pdf",
                "%PDF-1.7\n day khong phai PDF hop le".getBytes());

        mockMvc.perform(uploadRequest(owner, project.getId(), corrupt)).andExpect(status().isBadRequest());

        assertThat(attachmentRows()).isZero();
        assertThat(storedFiles()).isEmpty();
    }

    private long upload(TestUser user, Project project, MockMultipartFile file) throws Exception {
        String body = mockMvc.perform(uploadRequest(user, project.getId(), file))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("id").asLong();
    }
}
