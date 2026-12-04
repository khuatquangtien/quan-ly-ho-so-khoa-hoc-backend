package vn.edu.epu.quanlyhoso.messaging.rabbit;

import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.messaging.MessagingConstants;
import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.messaging.handler.NotificationEventHandler;
import vn.edu.epu.quanlyhoso.messaging.handler.SearchIndexEventHandler;

/**
 * Consumer RabbitMQ. Nếu handler ném lỗi, Spring AMQP retry theo cấu hình
 * ({@code spring.rabbitmq.listener.simple.retry.*}); hết lượt thì tin nhắn bị từ chối
 * và RabbitMQ chuyển nó sang hàng đợi DLQ tương ứng.
 */
@Component
@ConditionalOnProperty(name = "app.messaging.rabbitmq.enabled", havingValue = "true")
public class DomainEventListeners {

    private final SearchIndexEventHandler searchIndexEventHandler;
    private final NotificationEventHandler notificationEventHandler;

    public DomainEventListeners(
            SearchIndexEventHandler searchIndexEventHandler,
            NotificationEventHandler notificationEventHandler) {
        this.searchIndexEventHandler = searchIndexEventHandler;
        this.notificationEventHandler = notificationEventHandler;
    }

    @RabbitListener(queues = MessagingConstants.SEARCH_INDEX_QUEUE)
    public void onSearchIndexEvent(SearchIndexEvent event) {
        searchIndexEventHandler.handle(event);
    }

    @RabbitListener(queues = MessagingConstants.NOTIFICATION_QUEUE)
    public void onNotificationEvent(NotificationEvent event) {
        notificationEventHandler.handle(event);
    }
}
