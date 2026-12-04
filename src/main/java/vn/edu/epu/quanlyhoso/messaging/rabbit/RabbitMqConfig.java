package vn.edu.epu.quanlyhoso.messaging.rabbit;

import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.DEAD_LETTER_EXCHANGE;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.EVENTS_EXCHANGE;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.NOTIFICATION_DLQ;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.NOTIFICATION_QUEUE;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.NOTIFICATION_ROUTING_KEY;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.SEARCH_INDEX_DLQ;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.SEARCH_INDEX_QUEUE;
import static vn.edu.epu.quanlyhoso.messaging.MessagingConstants.SEARCH_INDEX_ROUTING_KEY;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Khai báo hạ tầng RabbitMQ (tự tạo khi ứng dụng kết nối broker):
 * <ul>
 *   <li>Topic exchange {@code qlhs.events} nhận mọi sự kiện nghiệp vụ.</li>
 *   <li>Hàng đợi bền vững (durable) cho từng loại consumer; tin nhắn persistent nên không mất khi broker khởi động lại.</li>
 *   <li>Dead-letter exchange: tin nhắn lỗi sau số lần retry tối đa được chuyển sang hàng đợi DLQ để điều tra,
 *       không bị vứt bỏ và không chặn các tin nhắn sau.</li>
 * </ul>
 */
@Configuration
@ConditionalOnProperty(name = "app.messaging.rabbitmq.enabled", havingValue = "true")
public class RabbitMqConfig {

    @Bean
    public MessageConverter jacksonMessageConverter(ObjectMapper objectMapper) {
        return new Jackson2JsonMessageConverter(objectMapper);
    }

    @Bean
    public Declarables messagingTopology() {
        TopicExchange events = new TopicExchange(EVENTS_EXCHANGE, true, false);
        DirectExchange deadLetters = new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);

        Queue searchIndex = workQueue(SEARCH_INDEX_QUEUE, SEARCH_INDEX_DLQ);
        Queue searchIndexDlq = QueueBuilder.durable(SEARCH_INDEX_DLQ).build();
        Queue notification = workQueue(NOTIFICATION_QUEUE, NOTIFICATION_DLQ);
        Queue notificationDlq = QueueBuilder.durable(NOTIFICATION_DLQ).build();

        return new Declarables(
                events, deadLetters,
                searchIndex, searchIndexDlq, notification, notificationDlq,
                bind(searchIndex, events, SEARCH_INDEX_ROUTING_KEY),
                bind(notification, events, NOTIFICATION_ROUTING_KEY),
                BindingBuilder.bind(searchIndexDlq).to(deadLetters).with(SEARCH_INDEX_DLQ),
                BindingBuilder.bind(notificationDlq).to(deadLetters).with(NOTIFICATION_DLQ));
    }

    private static Queue workQueue(String name, String deadLetterQueue) {
        return QueueBuilder.durable(name)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(deadLetterQueue)
                .build();
    }

    private static Binding bind(Queue queue, TopicExchange exchange, String routingKey) {
        return BindingBuilder.bind(queue).to(exchange).with(routingKey);
    }
}
