package vn.edu.epu.quanlyhoso.messaging;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.messaging.handler.NotificationEventHandler;
import vn.edu.epu.quanlyhoso.messaging.handler.SearchIndexEventHandler;

/**
 * Xử lý sự kiện đồng bộ, không cần RabbitMQ (môi trường phát triển hoặc khi tắt messaging).
 */
@Component
@ConditionalOnProperty(name = "app.messaging.rabbitmq.enabled", havingValue = "false", matchIfMissing = true)
public class DirectDomainEventPublisher implements DomainEventPublisher {

    private final SearchIndexEventHandler searchIndexEventHandler;
    private final NotificationEventHandler notificationEventHandler;

    public DirectDomainEventPublisher(
            SearchIndexEventHandler searchIndexEventHandler,
            NotificationEventHandler notificationEventHandler) {
        this.searchIndexEventHandler = searchIndexEventHandler;
        this.notificationEventHandler = notificationEventHandler;
    }

    @Override
    public void publish(SearchIndexEvent event) {
        searchIndexEventHandler.handleSafely(event);
    }

    @Override
    public void publish(NotificationEvent event) {
        notificationEventHandler.handleSafely(event);
    }
}
