package vn.edu.epu.quanlyhoso.attachment.service;

import vn.edu.epu.quanlyhoso.attachment.entity.ExtractionStatus;

/**
 * Kết quả trích xuất văn bản. Thay cho việc trả về chuỗi rỗng khi lỗi, để nơi gọi
 * phân biệt được tệp hỏng/bị từ chối với tệp hợp lệ nhưng không có chữ.
 */
public record ExtractionResult(ExtractionStatus status, String text, String message) {

    public ExtractionResult {
        text = text == null ? "" : text;
    }

    public static ExtractionResult success(String text) {
        return new ExtractionResult(ExtractionStatus.SUCCESS, text, null);
    }

    public static ExtractionResult truncated(String text, int limit) {
        return new ExtractionResult(ExtractionStatus.TRUNCATED, text,
                "Nội dung vượt " + limit + " ký tự, chỉ lưu phần đầu");
    }

    public static ExtractionResult noText(String message) {
        return new ExtractionResult(ExtractionStatus.NO_TEXT, "", message);
    }

    public static ExtractionResult failed(String message) {
        return new ExtractionResult(ExtractionStatus.FAILED, "", message);
    }

    public static ExtractionResult rejected(String message) {
        return new ExtractionResult(ExtractionStatus.REJECTED, "", message);
    }

    public static ExtractionResult timeout(long timeoutMillis) {
        return new ExtractionResult(ExtractionStatus.TIMEOUT, "",
                "Quá thời gian trích xuất cho phép (" + timeoutMillis + " ms)");
    }

    /** Tệp đọc được (có thể không có chữ) – được phép lưu. */
    public boolean isAcceptable() {
        return status == ExtractionStatus.SUCCESS
                || status == ExtractionStatus.TRUNCATED
                || status == ExtractionStatus.NO_TEXT;
    }

    public boolean hasText() {
        return !text.isBlank();
    }
}
