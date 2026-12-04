package vn.edu.epu.quanlyhoso.notification.service;

import java.util.List;

import jakarta.persistence.EntityNotFoundException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.edu.epu.quanlyhoso.lecturer.service.CurrentLecturerService;
import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.notification.dto.NotificationResponse;
import vn.edu.epu.quanlyhoso.notification.entity.Notification;
import vn.edu.epu.quanlyhoso.notification.repository.NotificationRepository;

@Service
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final CurrentLecturerService currentLecturerService;

    public NotificationService(NotificationRepository notificationRepository,
            CurrentLecturerService currentLecturerService) {
        this.notificationRepository = notificationRepository;
        this.currentLecturerService = currentLecturerService;
    }

    @Transactional
    public Notification create(NotificationEvent event) {
        Notification notification = new Notification();
        notification.setRecipientLecturerId(event.recipientLecturerId());
        notification.setType(event.type());
        notification.setTitle(event.title());
        notification.setMessage(event.message());
        notification.setProjectId(event.projectId());
        notification.setRead(false);
        return notificationRepository.save(notification);
    }

    @Transactional(readOnly = true)
    public List<NotificationResponse> getMyNotifications() {
        Integer lecturerId = currentLecturerService.getCurrentLecturerOrThrow().getId();
        return notificationRepository.findTop50ByRecipientLecturerIdOrderByCreatedAtDescIdDesc(lecturerId)
                .stream().map(NotificationResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public long countMyUnread() {
        Integer lecturerId = currentLecturerService.getCurrentLecturerOrThrow().getId();
        return notificationRepository.countByRecipientLecturerIdAndReadFalse(lecturerId);
    }

    @Transactional
    public NotificationResponse markAsRead(Long notificationId) {
        Integer lecturerId = currentLecturerService.getCurrentLecturerOrThrow().getId();
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new EntityNotFoundException("Notification not found with id: " + notificationId));
        if (!notification.getRecipientLecturerId().equals(lecturerId)) {
            throw new AccessDeniedException("Bạn không có quyền với thông báo này");
        }
        notification.setRead(true);
        return NotificationResponse.from(notificationRepository.save(notification));
    }
}
