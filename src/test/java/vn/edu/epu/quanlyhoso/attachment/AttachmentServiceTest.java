package vn.edu.epu.quanlyhoso.attachment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentResponse;
import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.AttachmentType;
import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;
import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentAccessService;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentService;
import vn.edu.epu.quanlyhoso.attachment.service.DocumentTextExtractorService;
import vn.edu.epu.quanlyhoso.project.entity.Project;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;

/**
 * Kiểm thử đơn vị AttachmentService: tải lên, lưu tệp, lỗi DB, xóa tệp, lỗi reindex, rollback và phân quyền.
 */
public class AttachmentServiceTest {

    private static final Long PROJECT_ID = 7L;

    @TempDir
    Path uploadDir;

    private AttachmentRepository attachmentRepository;
    private ProjectRepository projectRepository;
    private ProjectSearchIndexService indexService;
    private AttachmentAccessService accessService;
    private AttachmentService service;
    private Project project;

    @BeforeEach
    void setUp() {
        attachmentRepository = mock(AttachmentRepository.class);
        projectRepository = mock(ProjectRepository.class);
        indexService = mock(ProjectSearchIndexService.class);
        accessService = mock(AttachmentAccessService.class);
        project = new Project();
        project.setId(PROJECT_ID.intValue());
        when(projectRepository.findById(PROJECT_ID.intValue())).thenReturn(Optional.of(project));
        when(attachmentRepository.save(any(Attachment.class))).thenAnswer(invocation -> {
            Attachment attachment = invocation.getArgument(0);
            attachment.setId(99L);
            return attachment;
        });
        service = new AttachmentService(attachmentRepository, new DocumentTextExtractorService(),
                projectRepository, indexService, accessService, uploadDir.toString());
    }

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    public void uploadShouldStoreFileExtractTextSaveRecordAndReindex() throws IOException {
        AttachmentResponse response = service.uploadFile(pdfUpload("de-cuong.pdf", "Vietnamese smart grid"),
                AttachmentType.PROJECT_PROPOSAL, PROJECT_ID, null);

        ArgumentCaptor<Attachment> saved = ArgumentCaptor.forClass(Attachment.class);
        verify(attachmentRepository).save(saved.capture());
        assertEquals(ExtractionStatus.SUCCESS, saved.getValue().getExtractionStatus());
        assertTrue(saved.getValue().getExtractedText().contains("Vietnamese smart grid"));
        assertTrue(Files.exists(Path.of(saved.getValue().getFilePath())), "Tệp phải được lưu trên đĩa");
        assertEquals(1, countStoredFiles());
        assertEquals(99L, response.getId());
        verify(indexService).indexProject(project);
    }

    @Test
    public void uploadShouldDeleteStoredFileWhenDatabaseSaveFails() throws IOException {
        when(attachmentRepository.save(any(Attachment.class)))
                .thenThrow(new DataAccessResourceFailureException("MySQL mất kết nối"));

        assertThrows(DataAccessResourceFailureException.class, () -> service.uploadFile(
                pdfUpload("bao-cao.pdf", "content"), AttachmentType.PROJECT_FINAL, PROJECT_ID, null));

        assertEquals(0, countStoredFiles(), "Không được để lại tệp rác khi lưu DB thất bại");
        verify(indexService, never()).indexProject(any());
    }

    @Test
    public void uploadShouldDeleteStoredFileWhenTransactionRollsBackAtCommit() throws IOException {
        TransactionSynchronizationManager.initSynchronization();

        service.uploadFile(pdfUpload("bao-cao.pdf", "content"), AttachmentType.PROJECT_FINAL, PROJECT_ID, null);
        assertEquals(1, countStoredFiles());
        verify(indexService, never()).indexProject(any()); // chưa commit -> chưa cập nhật chỉ mục

        // Giả lập lỗi khi commit: transaction manager gọi afterCompletion(ROLLED_BACK).
        completeTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertEquals(0, countStoredFiles(), "Rollback phải dọn tệp vừa ghi");
        verify(indexService, never()).indexProject(any());
    }

    @Test
    public void uploadShouldRejectCorruptedFileAndLeaveNoFileBehind() {
        MockMultipartFile corrupt = new MockMultipartFile("file", "hong.pdf", "application/pdf",
                "%PDF-1.7\n rác không phải PDF".getBytes());

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> service.uploadFile(corrupt, AttachmentType.PROJECT_PROPOSAL, PROJECT_ID, null));

        assertTrue(exception.getMessage().contains("FAILED"));
        assertEquals(0, countStoredFiles());
        verify(attachmentRepository, never()).save(any());
    }

    @Test
    public void uploadShouldSucceedEvenWhenReindexFails() throws IOException {
        doThrow(new IllegalStateException("Lucene index locked")).when(indexService).indexProject(any());

        AttachmentResponse response = service.uploadFile(pdfUpload("a.pdf", "text"),
                AttachmentType.PROJECT_PROPOSAL, PROJECT_ID, null);

        assertEquals(99L, response.getId(), "Lỗi chỉ mục không được làm hỏng thao tác tải lên");
        assertEquals(1, countStoredFiles());
    }

    @Test
    public void uploadShouldBeDeniedBeforeWritingAnyFile() {
        doThrow(new AccessDeniedException("denied")).when(accessService).checkCanModify(PROJECT_ID, null);

        assertThrows(AccessDeniedException.class, () -> service.uploadFile(pdfUpload("a.pdf", "x"),
                AttachmentType.PROJECT_PROPOSAL, PROJECT_ID, null));

        assertEquals(0, countStoredFiles());
        verify(attachmentRepository, never()).save(any());
    }

    @Test
    public void deleteShouldRemoveRecordThenFileAndReindex() throws IOException {
        Attachment attachment = storedAttachment();

        service.delete(attachment.getId());

        verify(attachmentRepository).delete(attachment);
        assertFalse(Files.exists(Path.of(attachment.getFilePath())));
        verify(indexService).indexProject(project);
    }

    @Test
    public void deleteShouldKeepFileUntilTransactionCommits() throws IOException {
        Attachment attachment = storedAttachment();
        TransactionSynchronizationManager.initSynchronization();

        service.delete(attachment.getId());
        assertTrue(Files.exists(Path.of(attachment.getFilePath())), "Chưa commit thì chưa được xóa tệp");

        completeTransaction(TransactionSynchronization.STATUS_COMMITTED);
        assertFalse(Files.exists(Path.of(attachment.getFilePath())));
        verify(indexService).indexProject(project);
    }

    @Test
    public void deleteShouldKeepFileWhenTransactionRollsBack() throws IOException {
        Attachment attachment = storedAttachment();
        TransactionSynchronizationManager.initSynchronization();

        service.delete(attachment.getId());
        completeTransaction(TransactionSynchronization.STATUS_ROLLED_BACK);

        assertTrue(Files.exists(Path.of(attachment.getFilePath())), "Rollback thì tệp phải còn nguyên");
        verify(indexService, never()).indexProject(any());
    }

    @Test
    public void deleteShouldKeepFileWhenDatabaseDeleteFails() throws IOException {
        Attachment attachment = storedAttachment();
        doThrow(new DataAccessResourceFailureException("DB down")).when(attachmentRepository).delete(attachment);

        assertThrows(DataAccessResourceFailureException.class, () -> service.delete(attachment.getId()));

        assertTrue(Files.exists(Path.of(attachment.getFilePath())), "DB lỗi thì không được mất tệp");
    }

    @Test
    public void deleteShouldBeDeniedForUserWithoutPermission() throws IOException {
        Attachment attachment = storedAttachment();
        doThrow(new AccessDeniedException("denied")).when(accessService).checkCanModify(attachment);

        assertThrows(AccessDeniedException.class, () -> service.delete(attachment.getId()));

        verify(attachmentRepository, never()).delete(any());
        assertTrue(Files.exists(Path.of(attachment.getFilePath())));
    }

    @Test
    public void listingShouldCheckPermissionAndNotExposeExtractedTextOrPath() {
        Attachment attachment = new Attachment();
        attachment.setId(1L);
        attachment.setProjectId(PROJECT_ID);
        attachment.setFileName("a.pdf");
        attachment.setFilePath("/secret/path/a.pdf");
        attachment.setExtractedText("noi dung dai");
        when(attachmentRepository.findByProjectId(PROJECT_ID)).thenReturn(List.of(attachment));

        List<AttachmentResponse> result = service.findByProjectId(PROJECT_ID);

        verify(accessService).checkCanView(PROJECT_ID, null);
        assertEquals(1, result.size());
        assertEquals("a.pdf", result.get(0).getFileName());
    }

    @Test
    public void listingShouldBeDeniedForUserWithoutPermission() {
        doThrow(new AccessDeniedException("denied")).when(accessService).checkCanView(PROJECT_ID, null);

        assertThrows(AccessDeniedException.class, () -> service.findByProjectId(PROJECT_ID));
        verify(attachmentRepository, never()).findByProjectId(any());
    }

    private Attachment storedAttachment() throws IOException {
        Path file = Files.writeString(uploadDir.resolve("stored.pdf"), "pdf");
        Attachment attachment = new Attachment();
        attachment.setId(5L);
        attachment.setProjectId(PROJECT_ID);
        attachment.setFileName("stored.pdf");
        attachment.setFilePath(file.toString());
        when(attachmentRepository.findById(5L)).thenReturn(Optional.of(attachment));
        return attachment;
    }

    private static void completeTransaction(int status) {
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        if (status == TransactionSynchronization.STATUS_COMMITTED) {
            synchronizations.forEach(TransactionSynchronization::afterCommit);
        }
        synchronizations.forEach(sync -> sync.afterCompletion(status));
        TransactionSynchronizationManager.clearSynchronization();
    }

    private long countStoredFiles() {
        try (Stream<Path> files = Files.list(uploadDir)) {
            return files.count();
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static MockMultipartFile pdfUpload(String name, String text) throws IOException {
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(PDType1Font.HELVETICA, 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            pdf.save(out);
            return new MockMultipartFile("file", name, "application/pdf", out.toByteArray());
        }
    }
}
