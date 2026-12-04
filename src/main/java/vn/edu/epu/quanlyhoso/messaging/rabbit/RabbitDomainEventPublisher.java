package vn.edu.epu.quanlyhoso.messaging.rabbit;

import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.EVENTS_EXCHANGE;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.NOTIFICATION_ROUTING_KEY;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.SEARCH_INDEX_ROUTING_KEY;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import vn.edu.epu.quanlyhoso.messaging.DomainEventPublisher;
import vn.edu.epu.quanlyhoso.messaging.event.NotificationEvent;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.messaging.handler.NotificationEventHandler;
import vn.edu.epu.quanlyhoso.messaging.handler.SearchIndexEventHandler;

/**
 * Gửi sự kiện qua RabbitMQ để xử lý bất đồng bộ: request của người dùng trả về ngay,
 * việc cập nhật chỉ mục Lucene và tạo thông báo do consumer đảm nhận.
 *
 * <p>Độ tin cậy:
 * <ul>
 *   <li>Mỗi tin nhắn được broker xác nhận (publisher confirm) trước khi coi là đã gửi.</li>
 *   <li>Việc gửi chạy trên một luồng nền riêng (giữ thứ tự sự kiện): broker chậm/treo không làm treo request.</li>
 *   <li>Gửi thất bại hoặc không được xác nhận → sự kiện được xử lý trực tiếp (không mất), và trong
 *       {@value #CIRCUIT_OPEN_MILLIS} ms sau đó bỏ qua broker (circuit breaker) để không dồn ứ.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "app.messaging.rabbitmq.enabled", havingValue = "true")
public class RabbitDomainEventPublisher implements DomainEventPublisher, DisposableBean {

    private static final Logger LOGGER = LoggerFactory.getLogger(RabbitDomainEventPublisher.class);
    private static final long CONFIRM_TIMEOUT_MILLIS = 3_000;
    static final long CIRCUIT_OPEN_MILLIS = 30_000;
    private static final int MAX_PENDING_EVENTS = 10_000;

    private final RabbitTemplate rabbitTemplate;
    private final SearchIndexEventHandler searchIndexEventHandler;
    private final NotificationEventHandler notificationEventHandler;
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING_EVENTS), runnable -> {
                Thread thread = new Thread(runnable, "rabbitmq-event-publisher");
                thread.setDaemon(true);
                return thread;
            });
    private volatile long brokerUnavailableUntil;

    public RabbitDomainEventPublisher(
            RabbitTemplate rabbitTemplate,
            SearchIndexEventHandler searchIndexEventHandler,
            NotificationEventHandler notificationEventHandler) {
        this.rabbitTemplate = rabbitTemplate;
        this.searchIndexEventHandler = searchIndexEventHandler;
        this.notificationEventHandler = notificationEventHandler;
    }

    @Override
    public void publish(SearchIndexEvent event) {
        dispatch(SEARCH_INDEX_ROUTING_KEY, event, () -> searchIndexEventHandler.handleSafely(event));
    }

    @Override
    public void publish(NotificationEvent event) {
        dispatch(NOTIFICATION_ROUTING_KEY, event, () -> notificationEventHandler.handleSafely(event));
    }

    private void dispatch(String routingKey, Object event, Runnable directHandling) {
        try {
            sender.execute(() -> sendOrHandleDirectly(routingKey, event, directHandling));
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Hàng đợi gửi sự kiện đầy, xử lý trực tiếp sự kiện {}", event);
            directHandling.run();
        }
    }

    private void sendOrHandleDirectly(String routingKey, Object event, Runnable directHandling) {
        if (System.currentTimeMillis() < brokerUnavailableUntil) {
            directHandling.run();
            return;
        }
        try {
            sendConfirmed(routingKey, event);
        } catch (AmqpException | IllegalStateException exception) {
            brokerUnavailableUntil = System.currentTimeMillis() + CIRCUIT_OPEN_MILLIS;
            LOGGER.warn("RabbitMQ không khả dụng ({}), xử lý trực tiếp sự kiện {} và tạm bỏ qua broker {} ms",
                    exception.getMessage(), event, CIRCUIT_OPEN_MILLIS);
            directHandling.run();
        }
    }

    /**
     * Gửi và chờ broker xác nhận. Không có xác nhận trong thời hạn → ném AmqpException,
     * thay vì "gửi xong" nhưng tin nhắn thực ra đã mất.
     */
    private void sendConfirmed(String routingKey, Object event) {
        rabbitTemplate.invoke(operations -> {
            operations.convertAndSend(EVENTS_EXCHANGE, routingKey, event);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MILLIS);
            return null;
        });
    }

    /** Đóng circuit breaker: thử gửi qua broker ngay ở sự kiện kế tiếp (dùng khi vận hành/kiểm thử). */
    public void resetCircuitBreaker() {
        brokerUnavailableUntil = 0;
    }

    /** Khi tắt ứng dụng: gửi nốt các sự kiện còn chờ (tối đa 10 giây). */
    @Override
    public void destroy() throws InterruptedException {
        sender.shutdown();
        if (!sender.awaitTermination(10, TimeUnit.SECONDS)) {
            LOGGER.warn("Còn {} sự kiện chưa gửi khi tắt ứng dụng", sender.getQueue().size());
            sender.shutdownNow();
        }
    }
}
