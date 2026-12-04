package vn.edu.epu.quanlyhoso.attachment.controller;

import java.util.List;

import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentExtractedTextResponse;
import vn.edu.epu.quanlyhoso.attachment.dto.response.AttachmentResponse;
import vn.edu.epu.quanlyhoso.attachment.entity.Attachment;
import vn.edu.epu.quanlyhoso.attachment.entity.AttachmentType;
import vn.edu.epu.quanlyhoso.attachment.service.AttachmentService;

/**
 * API tệp đính kèm. Mọi endpoint yêu cầu vai trò ADMIN/LECTURER (@PreAuthorize),
 * và tầng service kiểm tra thêm quyền trên đúng đề tài/bài báo sở hữu tệp (AttachmentAccessService).
 */
@RestController
@RequestMapping("/api/attachments")
@PreAuthorize("hasAnyAuthority('ADMIN', 'LECTURER')")
public class AttachmentController {

    private final AttachmentService attachmentService;

    public AttachmentController(AttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AttachmentResponse> uploadFile(
            @RequestParam("file") MultipartFile file,
            @RequestParam("fileType") AttachmentType fileType,
            @RequestParam(value = "projectId", required = false) Long projectId,
            @RequestParam(value = "paperId", required = false) Long paperId) {
        AttachmentResponse response = attachmentService.uploadFile(file, fileType, projectId, paperId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{attachmentId}")
    public ResponseEntity<Resource> viewFile(@PathVariable Long attachmentId) {
        return fileResponse(attachmentId, "inline");
    }

    @GetMapping("/{attachmentId}/download")
    public ResponseEntity<Resource> downloadFile(@PathVariable Long attachmentId) {
        return fileResponse(attachmentId, "attachment");
    }

    /** Xem nội dung văn bản Apache Tika đã trích xuất từ tệp PDF/DOCX (dữ liệu được Lucene lập chỉ mục). */
    @GetMapping("/{attachmentId}/extracted-text")
    public ResponseEntity<AttachmentExtractedTextResponse> getExtractedText(@PathVariable Long attachmentId) {
        return ResponseEntity.ok(attachmentService.getExtractedText(attachmentId));
    }

    @GetMapping("/projects/{projectId}")
    public ResponseEntity<List<AttachmentResponse>> findByProjectId(@PathVariable Long projectId) {
        return ResponseEntity.ok(attachmentService.findByProjectId(projectId));
    }

    @GetMapping("/papers/{paperId}")
    public ResponseEntity<List<AttachmentResponse>> findByPaperId(@PathVariable Long paperId) {
        return ResponseEntity.ok(attachmentService.findByPaperId(paperId));
    }

    @DeleteMapping("/{attachmentId}")
    public ResponseEntity<Void> delete(@PathVariable Long attachmentId) {
        attachmentService.delete(attachmentId);
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Resource> fileResponse(Long attachmentId, String disposition) {
        Attachment attachment = attachmentService.getAttachmentForView(attachmentId);
        Resource resource = attachmentService.loadFile(attachment);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        disposition + "; filename=\"" + attachment.getFileName() + "\"")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(resolveMediaType(attachment.getFileName()))
                .body(resource);
    }

    private MediaType resolveMediaType(String fileName) {
        if (fileName != null && fileName.toLowerCase().endsWith(".docx")) {
            return MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        }
        return MediaType.APPLICATION_PDF;
    }
}
