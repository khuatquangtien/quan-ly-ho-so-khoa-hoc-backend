package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentResponse;
import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.AttachmentType;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentService;
import vn.edu.epu.quanlyhoso.project.entity.Project;

/**
 * Kiểm thử transaction và rollback với transaction manager + MySQL thật:
 * tệp vật lý, bản ghi DB và chỉ mục Lucene phải luôn nhất quán khi commit, rollback hoặc DB báo lỗi.
 */
class TransactionRollbackIT extends MySqlIntegrationTestBase {

    @Autowired
    private AttachmentService attachmentService;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void restoreSchemaAndSecurity() {
        SecurityContextHolder.clearContext();
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_block_attachment_delete");
        jdbcTemplate.execute("ALTER TABLE attachments MODIFY file_name VARCHAR(255) NOT NULL");
    }

    @Test
    void committedUploadIsPersistedStoredAndIndexedAfterCommit() {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai commit");
        loginAs(owner);

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            attachmentService.uploadFile(docx("a.docx", "Nghiên cứu geothermal"),
                    AttachmentType.PROJECT_PROPOSAL, project.getId().longValue(), null);
            // Trong transaction: chỉ mục chưa được cập nhật (chỉ chạy sau commit)
            assertThat(luceneSearch("geothermal")).isEmpty();
        });

        assertThat(attachmentRows()).isEqualTo(1);
        assertThat(storedFiles()).hasSize(1);
        assertThat(luceneSearch("geothermal")).containsExactly(project.getId());
    }

    @Test
    void uploadRolledBackByOuterTransactionLeavesNoRowNoFileAndNoIndexEntry() {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai rollback");
        loginAs(owner);

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            attachmentService.uploadFile(docx("a.docx", "Nghiên cứu superconductor"),
                    AttachmentType.PROJECT_PROPOSAL, project.getId().longValue(), null);
            assertThat(storedFiles()).hasSize(1); // tệp đã ghi trong lúc transaction đang mở
            tx.setRollbackOnly();
        });

        assertThat(attachmentRows()).isZero();
        assertThat(storedFiles()).as("Rollback phải dọn tệp đã ghi").isEmpty();
        assertThat(luceneSearch("superconductor")).isEmpty();
    }

    @Test
    void deleteRolledBackByOuterTransactionKeepsRowAndFile() {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai giu tep");
        loginAs(owner);
        AttachmentResponse uploaded = attachmentService.uploadFile(docx("a.docx", "Nghiên cứu microcontroller"),
                AttachmentType.PROJECT_PROPOSAL, project.getId().longValue(), null);
        Path file = Path.of(attachmentRepository.findById(uploaded.getId()).orElseThrow().getFilePath());

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            attachmentService.delete(uploaded.getId());
            assertThat(Files.exists(file)).as("Chưa commit thì chưa xóa tệp").isTrue();
            tx.setRollbackOnly();
        });

        assertThat(attachmentRows()).isEqualTo(1);
        assertThat(Files.exists(file)).as("Rollback thì tệp phải còn").isTrue();
        assertThat(luceneSearch("microcontroller")).containsExactly(project.getId());
    }

    @Test
    void realDatabaseErrorDuringUploadRollsBackAndRemovesWrittenFile() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai loi DB");
        // Lỗi thật từ MySQL (strict mode): tên tệp dài hơn cột cho phép -> "Data too long" khi INSERT.
        jdbcTemplate.execute("ALTER TABLE attachments MODIFY file_name VARCHAR(5) NOT NULL");

        mockMvc.perform(uploadRequest(owner, project.getId(), docx("thuyet-minh-dai.docx", "Nghiên cứu cryptography")))
                .andExpect(status().is5xxServerError());

        assertThat(attachmentRows()).isZero();
        assertThat(storedFiles()).as("Không để lại tệp rác khi MySQL từ chối bản ghi").isEmpty();
        assertThat(luceneSearch("cryptography")).isEmpty();
    }

    @Test
    void realDatabaseErrorDuringDeleteKeepsRowAndFile() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai khong xoa duoc");
        loginAs(owner);
        AttachmentResponse uploaded = attachmentService.uploadFile(docx("a.docx", "Nghiên cứu transformer"),
                AttachmentType.PROJECT_PROPOSAL, project.getId().longValue(), null);
        Attachment row = attachmentRepository.findById(uploaded.getId()).orElseThrow();
        SecurityContextHolder.clearContext();
        // Lỗi thật từ MySQL: trigger chặn DELETE.
        jdbcTemplate.execute("CREATE TRIGGER trg_block_attachment_delete BEFORE DELETE ON attachments "
                + "FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'delete blocked by test'");

        mockMvc.perform(as(owner, delete("/api/attachments/{id}", uploaded.getId())))
                .andExpect(status().is5xxServerError());

        assertThat(attachmentRows()).isEqualTo(1);
        assertThat(Files.exists(Path.of(row.getFilePath()))).as("DB lỗi thì không được mất tệp").isTrue();
        assertThat(luceneSearch("transformer")).containsExactly(project.getId());
    }

    private static void loginAs(TestUser user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user.account(), null, user.account().getAuthorities()));
    }
}
