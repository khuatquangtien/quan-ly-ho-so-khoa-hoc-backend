package vn.edu.epu.quanlyhoso.messaging.event;

/**
 * Yêu cầu đồng bộ chỉ mục Lucene cho một đề tài. Chỉ mang ID: consumer luôn đọc trạng thái mới nhất
 * từ MySQL, nên xử lý lặp lại (retry, gửi trùng) vẫn cho cùng kết quả (idempotent).
 */
public record SearchIndexEvent(Action action, Integer projectId) {

    public enum Action {
        /** Thêm mới hoặc cập nhật tài liệu của đề tài (kể cả khi tệp đính kèm thay đổi). */
        UPSERT,
        /** Xóa đề tài khỏi chỉ mục. */
        DELETE
    }

    public static SearchIndexEvent upsert(Integer projectId) {
        return new SearchIndexEvent(Action.UPSERT, projectId);
    }

    public static SearchIndexEvent delete(Integer projectId) {
        return new SearchIndexEvent(Action.DELETE, projectId);
    }
}
