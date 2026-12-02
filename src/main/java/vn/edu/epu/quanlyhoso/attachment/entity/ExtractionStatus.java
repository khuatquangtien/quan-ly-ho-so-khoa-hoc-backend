package vn.edu.epu.quanlyhoso.attachment.entity;

/**
 * Trạng thái trích xuất văn bản của tệp đính kèm, lưu cùng bản ghi để phân biệt
 * "tệp hợp lệ nhưng không có chữ" với "tệp lỗi / bị từ chối".
 */
public enum ExtractionStatus {
    /** Trích xuất đầy đủ nội dung. */
    SUCCESS,
    /** Trích xuất thành công nhưng nội dung bị cắt theo giới hạn ký tự lưu trữ. */
    TRUNCATED,
    /** Tệp hợp lệ nhưng không có lớp văn bản (thường là PDF scan) – cần OCR. */
    NO_TEXT,
    /** Tệp hỏng, mã hóa hoặc không đọc được. */
    FAILED,
    /** Tệp vượt giới hạn an toàn (số trang, dung lượng giải nén, tệp rỗng...). */
    REJECTED,
    /** Quá thời gian xử lý cho phép. */
    TIMEOUT,
    /** Bản ghi cũ, chưa từng được trích xuất. */
    PENDING
}
