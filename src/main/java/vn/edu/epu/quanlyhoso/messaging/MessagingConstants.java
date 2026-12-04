package vn.edu.epu.quanlyhoso.messaging;

/**
 * Tên exchange, hàng đợi và routing key RabbitMQ dùng chung cho producer và consumer.
 *
 * <pre>
 *                            ┌─ search.#        ─► qlhs.search-index  ─(lỗi 3 lần)─► qlhs.search-index.dlq
 * producer ─► qlhs.events ───┤
 *   (topic exchange)         └─ notification.#  ─► qlhs.notification  ─(lỗi 3 lần)─► qlhs.notification.dlq
 * </pre>
 */
public final class MessagingConstants {

    public static final String EVENTS_EXCHANGE = "qlhs.events";
    public static final String DEAD_LETTER_EXCHANGE = "qlhs.events.dlx";

    public static final String SEARCH_INDEX_QUEUE = "qlhs.search-index";
    public static final String SEARCH_INDEX_DLQ = "qlhs.search-index.dlq";
    public static final String NOTIFICATION_QUEUE = "qlhs.notification";
    public static final String NOTIFICATION_DLQ = "qlhs.notification.dlq";

    public static final String SEARCH_INDEX_ROUTING_KEY = "search.project";
    public static final String NOTIFICATION_ROUTING_KEY = "notification.lecturer";

    private MessagingConstants() {
    }
}
