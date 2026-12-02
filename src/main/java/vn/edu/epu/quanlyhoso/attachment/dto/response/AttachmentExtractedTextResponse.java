package vn.edu.epu.quanlyhoso.attachment.dto.response;

import java.time.LocalDateTime;

import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;

/**
 * Nội dung văn bản đã được Apache Tika trích xuất từ tệp đính kèm (PDF/DOCX)
 * và được dùng để lập chỉ mục tìm kiếm toàn văn bằng Apache Lucene.
 */
public class AttachmentExtractedTextResponse {

    private Long attachmentId;
    private String fileName;
    private Long projectId;
    private Long paperId;
    private ExtractionStatus extractionStatus;
    private String extractionMessage;
    private LocalDateTime extractedAt;
    private boolean extracted;
    private int characterCount;
    private String extractedText;

    public Long getAttachmentId() { return attachmentId; }
    public void setAttachmentId(Long attachmentId) { this.attachmentId = attachmentId; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }
    public Long getPaperId() { return paperId; }
    public void setPaperId(Long paperId) { this.paperId = paperId; }
    public ExtractionStatus getExtractionStatus() { return extractionStatus; }
    public void setExtractionStatus(ExtractionStatus extractionStatus) { this.extractionStatus = extractionStatus; }
    public String getExtractionMessage() { return extractionMessage; }
    public void setExtractionMessage(String extractionMessage) { this.extractionMessage = extractionMessage; }
    public LocalDateTime getExtractedAt() { return extractedAt; }
    public void setExtractedAt(LocalDateTime extractedAt) { this.extractedAt = extractedAt; }
    public boolean isExtracted() { return extracted; }
    public void setExtracted(boolean extracted) { this.extracted = extracted; }
    public int getCharacterCount() { return characterCount; }
    public void setCharacterCount(int characterCount) { this.characterCount = characterCount; }
    public String getExtractedText() { return extractedText; }
    public void setExtractedText(String extractedText) { this.extractedText = extractedText; }
}
