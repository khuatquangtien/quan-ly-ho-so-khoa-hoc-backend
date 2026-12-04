package vn.edu.epu.quanlyhoso.messaging.handler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.notification.service.NotificationService;

/**
 * Lưu thông báo cho giảng viên nhận.
 */
@Component
public class NotificationEventHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationEventHandler.class);

    private final NotificationService notificationService;

    public NotificationEventHandler(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    public void handle(NotificationEvent event) {
        if (event == null || event.recipientLecturerId() == null || event.title() == null) {
            throw new IllegalArgumentException("Invalid notification event: " + event);
        }
        notificationService.create(event);
    }

    public void handleSafely(NotificationEvent event) {
        try {
            handle(event);
        } catch (RuntimeException exception) {
            LOGGER.warn("Không thể tạo thông báo cho sự kiện {}: {}", event, exception.getMessage());
        }
    }
}
