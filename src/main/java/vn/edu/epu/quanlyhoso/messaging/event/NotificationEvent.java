package vn.edu.epu.quanlyhoso.messaging.event;

/**
 * Thông báo gửi tới một giảng viên.
 *
 * @param recipientLecturerId giảng viên nhận
 * @param type                loại thông báo, ví dụ PROJECT_STATUS_CHANGED
 * @param title               tiêu đề ngắn
 * @param message             nội dung
 * @param projectId           đề tài liên quan (có thể null)
 */
public record NotificationEvent(
        Integer recipientLecturerId,
        String type,
        String title,
        String message,
        Integer projectId) {
}
