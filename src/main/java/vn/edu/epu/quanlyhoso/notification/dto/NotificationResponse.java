package vn.edu.epu.quanlyhoso.notification.dto;

import java.time.LocalDateTime;

import vn.edu.epu.quanlyhoso.notification.entity.Notification;

public record NotificationResponse(
        Long id,
        String type,
        String title,
        String message,
        Integer projectId,
        boolean read,
        LocalDateTime createdAt) {

    public static NotificationResponse from(Notification notification) {
        return new NotificationResponse(notification.getId(), notification.getType(), notification.getTitle(),
                notification.getMessage(), notification.getProjectId(), notification.isRead(),
                notification.getCreatedAt());
    }
}
