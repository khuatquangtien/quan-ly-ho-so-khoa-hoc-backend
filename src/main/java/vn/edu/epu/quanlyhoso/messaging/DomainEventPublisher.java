package vn.edu.epu.quanlyhoso.messaging;

import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;

/**
 * Điểm phát sự kiện nghiệp vụ. Có hai cài đặt:
 * <ul>
 *   <li>{@code RabbitDomainEventPublisher}: gửi qua RabbitMQ, xử lý bất đồng bộ
 *       (bật bằng {@code app.messaging.rabbitmq.enabled=true}).</li>
 *   <li>{@link DirectDomainEventPublisher}: xử lý đồng bộ ngay trong tiến trình (mặc định, khi chưa có broker).</li>
 * </ul>
 * Nơi gọi nên phát sự kiện <b>sau khi transaction commit</b> (xem {@code TransactionCallbacks.afterCommit}),
 * để consumer không đọc phải dữ liệu chưa commit hoặc đã bị rollback.
 */
public interface DomainEventPublisher {

    void publish(SearchIndexEvent event);

    void publish(NotificationEvent event);
}
