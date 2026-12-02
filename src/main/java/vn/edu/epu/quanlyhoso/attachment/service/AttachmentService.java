package vn.edu.epu.quanlyhoso.attachment.service;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import jakarta.persistence.EntityNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentExtractedTextResponse;
import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentResponse;
import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.AttachmentType;
import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;
import vn.edu.epu.quanlyhoso.attachment.repository.AttachmentRepository;
import vn.edu.epu.quanlyhoso.common.utils.TransactionCallbacks;
import vn.edu.epu.quanlyhoso.project.repository.ProjectRepository;
import vn.edu.epu.quanlyhoso.search.ProjectSearchIndexService;

/**
 * Quản lý tệp đính kèm.
 *
 * <p>Nguyên tắc đồng bộ tệp ↔ CSDL:
 * <ul>
 *   <li>Tải lên: ghi tệp trước; nếu trích xuất/lưu DB lỗi hoặc transaction rollback thì xóa tệp vừa ghi
 *       (không để lại tệp rác).</li>
 *   <li>Xóa: xóa bản ghi DB trước, chỉ xóa tệp vật lý <b>sau khi transaction commit</b>
 *       (DB lỗi thì tệp vẫn còn, không mất dữ liệu).</li>
 *   <li>Cập nhật chỉ mục Lucene sau commit; lỗi chỉ mục không làm hỏng thao tác chính.</li>
 * </ul>
 */
@Service
public class AttachmentService {

    private static final Logger LOGGER = LoggerFactory.getLogger(AttachmentService.class);

    private final AttachmentRepository attachmentRepository;
    private final DocumentTextExtractorService documentTextExtractorService;
    private final ProjectRepository projectRepository;
    private final ProjectSearchIndexService projectSearchIndexService;
    private final AttachmentAccessService accessService;
    private final Path uploadPath;

    public AttachmentService(
            AttachmentRepository attachmentRepository,
            DocumentTextExtractorService documentTextExtractorService,
            ProjectRepository projectRepository,
            ProjectSearchIndexService projectSearchIndexService,
            AttachmentAccessService accessService,
            @Value("${app.upload-dir:uploads}") String uploadDir) {
        this.attachmentRepository = attachmentRepository;
        this.documentTextExtractorService = documentTextExtractorService;
        this.projectRepository = projectRepository;
        this.projectSearchIndexService = projectSearchIndexService;
        this.accessService = accessService;
        this.uploadPath = Paths.get(uploadDir).toAbsolutePath().normalize();
        createUploadDirectory();
    }

    @Transactional
    public AttachmentResponse uploadFile(MultipartFile file, AttachmentType fileType, Long projectId, Long paperId) {
        validateOwner(projectId, paperId);
        accessService.checkCanModify(projectId, paperId);
        validateFile(file);

        String originalFileName = cleanFileName(file.getOriginalFilename());
        String storedFileName = UUID.randomUUID() + "_" + originalFileName;
        Path targetPath = uploadPath.resolve(storedFileName).normalize();
        if (!targetPath.startsWith(uploadPath)) {
            throw new IllegalArgumentException("Invalid file path");
        }

        try (InputStream inputStream = file.getInputStream()) {
            Files.copy(inputStream, targetPath, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot save file to server", exception);
        }
        // Lỗi xảy ra lúc commit (sau khi hàm đã return) vẫn phải dọn tệp vừa ghi.
        TransactionCallbacks.afterRollback(() -> deleteQuietly(targetPath));

        Attachment saved;
        try {
            ExtractionResult extraction = documentTextExtractorService.extract(targetPath);
            if (!extraction.isAcceptable()) {
                throw new IllegalArgumentException("Tệp không hợp lệ (" + extraction.status() + "): "
                        + extraction.message());
            }

            Attachment attachment = new Attachment();
            attachment.setFileName(originalFileName);
            attachment.setFilePath(targetPath.toString());
            attachment.setFileType(fileType);
            attachment.setProjectId(projectId);
            attachment.setPaperId(paperId);
            applyExtraction(attachment, extraction);
            saved = attachmentRepository.save(attachment);
        } catch (RuntimeException exception) {
            deleteQuietly(targetPath);
            throw exception;
        }

        TransactionCallbacks.afterCommit(() -> reindexProjectIfPresent(projectId));
        return toResponse(saved);
    }

    /** Lấy bản ghi tệp sau khi đã kiểm tra quyền xem. */
    public Attachment getAttachmentForView(Long attachmentId) {
        Attachment attachment = findAttachmentById(attachmentId);
        accessService.checkCanView(attachment);
        return attachment;
    }

    public Resource loadFile(Attachment attachment) {
        try {
            Path filePath = Paths.get(attachment.getFilePath()).normalize();
            Resource resource = new UrlResource(filePath.toUri());

            if (!resource.exists() || !resource.isReadable()) {
                throw new EntityNotFoundException("File does not exist on server");
            }

            return resource;
        } catch (MalformedURLException exception) {
            throw new IllegalStateException("Invalid file path", exception);
        }
    }

    /**
     * Trả về nội dung văn bản đã trích xuất. Bản ghi cũ (trước khi tích hợp Tika) được trích xuất lại và lưu.
     */
    @Transactional
    public AttachmentExtractedTextResponse getExtractedText(Long attachmentId) {
        Attachment attachment = getAttachmentForView(attachmentId);
        if (needsExtraction(attachment) && attachment.getFilePath() != null) {
            applyExtraction(attachment, documentTextExtractorService.extract(Paths.get(attachment.getFilePath())));
            attachmentRepository.save(attachment);
        }
        String text = attachment.getExtractedText() == null ? "" : attachment.getExtractedText();

        AttachmentExtractedTextResponse response = new AttachmentExtractedTextResponse();
        response.setAttachmentId(attachment.getId());
        response.setFileName(attachment.getFileName());
        response.setProjectId(attachment.getProjectId());
        response.setPaperId(attachment.getPaperId());
        response.setExtractionStatus(attachment.getExtractionStatus());
        response.setExtractionMessage(attachment.getExtractionMessage());
        response.setExtractedAt(attachment.getExtractedAt());
        response.setExtracted(!text.isBlank());
        response.setCharacterCount(text.length());
        response.setExtractedText(text);
        return response;
    }

    public Attachment findAttachmentById(Long attachmentId) {
        return attachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new EntityNotFoundException("Attachment not found with id: " + attachmentId));
    }

    public List<AttachmentResponse> findByProjectId(Long projectId) {
        accessService.checkCanView(projectId, null);
        return attachmentRepository.findByProjectId(projectId).stream().map(this::toResponse).toList();
    }

    public List<AttachmentResponse> findByPaperId(Long paperId) {
        accessService.checkCanView(null, paperId);
        return attachmentRepository.findByPaperId(paperId).stream().map(this::toResponse).toList();
    }

    @Transactional
    public void delete(Long id) {
        Attachment attachment = findAttachmentById(id);
        accessService.checkCanModify(attachment);
        Long projectId = attachment.getProjectId();
        Path filePath = Paths.get(attachment.getFilePath());

        attachmentRepository.delete(attachment);
        attachmentRepository.flush();

        // Chỉ xóa tệp vật lý khi bản ghi DB đã chắc chắn bị xóa.
        TransactionCallbacks.afterCommit(() -> {
            deleteQuietly(filePath);
            reindexProjectIfPresent(projectId);
        });
    }

    /** Áp dụng kết quả trích xuất vào bản ghi (dùng chung cho upload, backfill và rebuild chỉ mục). */
    public static void applyExtraction(Attachment attachment, ExtractionResult extraction) {
        attachment.setExtractedText(extraction.hasText() ? extraction.text() : null);
        attachment.setExtractionStatus(extraction.status());
        attachment.setExtractionMessage(truncate(extraction.message(), 500));
        attachment.setExtractedAt(LocalDateTime.now());
    }

    /** Bản ghi cũ chưa có trạng thái trích xuất (dữ liệu trước khi tích hợp Tika). */
    public static boolean needsExtraction(Attachment attachment) {
        return attachment.getExtractionStatus() == null
                || attachment.getExtractionStatus() == ExtractionStatus.PENDING;
    }

    private void reindexProjectIfPresent(Long projectId) {
        if (projectId == null) {
            return;
        }
        try {
            projectRepository.findById(projectId.intValue())
                    .ifPresent(projectSearchIndexService::indexProject);
        } catch (RuntimeException exception) {
            LOGGER.warn("Không thể đồng bộ chỉ mục Lucene sau khi cập nhật tệp đính kèm cho projectId={}: {}",
                    projectId, exception.getMessage());
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            // Tệp mồ côi vô hại hơn mất dữ liệu; ghi log để dọn định kỳ.
            LOGGER.warn("Không thể xóa tệp {}: {}", path, exception.getMessage());
        }
    }

    private void createUploadDirectory() {
        try {
            Files.createDirectories(uploadPath);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot create upload directory", exception);
        }
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("File is required");
        }

        String originalFileName = file.getOriginalFilename();
        if (originalFileName == null) {
            throw new IllegalArgumentException("Only PDF and DOCX files are allowed");
        }

        String lowerName = originalFileName.toLowerCase(Locale.ROOT);
        if (!lowerName.endsWith(".pdf") && !lowerName.endsWith(".docx")) {
            throw new IllegalArgumentException("Only PDF and DOCX files are allowed");
        }

        try (InputStream inputStream = file.getInputStream()) {
            String detectedMimeType = documentTextExtractorService.detectMimeType(inputStream, originalFileName);
            if (!documentTextExtractorService.isSupportedDocument(originalFileName, detectedMimeType)) {
                throw new IllegalArgumentException("Invalid file content type: " + detectedMimeType);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot inspect uploaded file", exception);
        }
    }

    private void validateOwner(Long projectId, Long paperId) {
        if (projectId == null && paperId == null) {
            throw new IllegalArgumentException("Project id or paper id is required");
        }
    }

    private String cleanFileName(String fileName) {
        return Paths.get(fileName).getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private AttachmentResponse toResponse(Attachment attachment) {
        AttachmentResponse response = new AttachmentResponse();
        response.setId(attachment.getId());
        response.setFileName(attachment.getFileName());
        response.setFileType(attachment.getFileType());
        response.setProjectId(attachment.getProjectId());
        response.setPaperId(attachment.getPaperId());
        response.setUploadedAt(attachment.getUploadedAt());
        response.setExtractionStatus(attachment.getExtractionStatus());
        return response;
    }
}
