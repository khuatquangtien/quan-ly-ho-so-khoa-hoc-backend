package vn.edu.epu.quanlyhoso.notification.controller;

import java.util.List;
import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import vn.edu.epu.quanlyhoso.notification.dto.NotificationResponse;
import vn.edu.epu.quanlyhoso.notification.service.NotificationService;

/** Thông báo của giảng viên đang đăng nhập (được tạo qua RabbitMQ). */
@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("hasAuthority('LECTURER')")
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/me")
    public List<NotificationResponse> getMyNotifications() {
        return notificationService.getMyNotifications();
    }

    @GetMapping("/me/unread-count")
    public Map<String, Long> countMyUnread() {
        return Map.of("unread", notificationService.countMyUnread());
    }

    @PatchMapping("/{id}/read")
    public NotificationResponse markAsRead(@PathVariable Long id) {
        return notificationService.markAsRead(id);
    }
}
