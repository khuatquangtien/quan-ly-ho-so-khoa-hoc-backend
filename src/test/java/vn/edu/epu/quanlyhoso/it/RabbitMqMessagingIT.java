package vn.edu.epu.quanlyhoso.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;

import vn.edu.epu.quanlyhoso.messaging.DomainEventPublisher;
import vn.edu.epu.quanlyhoso.messaging.MessagingConstants;
import vn.edu.epu.quanlyhoso.messaging.event.SearchIndexEvent;
import vn.edu.epu.quanlyhoso.messaging.rabbit.RabbitDomainEventPublisher;
import vn.edu.epu.quanlyhoso.project.entity.Project;

/**
 * Kiểm thử tích hợp RabbitMQ với broker thật (Testcontainers) + MySQL thật:
 * khai báo topology, xử lý bất đồng bộ, độ bền tin nhắn, retry + DLQ, thông báo và cơ chế dự phòng khi broker sự cố.
 */
class RabbitMqMessagingIT extends MySqlIntegrationTestBase {

    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        if (!RABBIT.isRunning()) {
            RABBIT.start();
        }
        registry.add("app.messaging.rabbitmq.enabled", () -> "true");
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        // Retry nhanh trong kiểm thử (sản phẩm dùng 1s, 2s)
        registry.add("spring.rabbitmq.listener.simple.retry.initial-interval", () -> "200ms");
    }

    @Autowired
    private AmqpAdmin amqpAdmin;
    @Autowired
    private RabbitTemplate rabbitTemplate;
    @Autowired
    private RabbitListenerEndpointRegistry listenerRegistry;
    @Autowired
    private DomainEventPublisher eventPublisher;

    @BeforeEach
    void purgeQueues() {
        listenerRegistry.start();
        ((RabbitDomainEventPublisher) eventPublisher).resetCircuitBreaker();
        amqpAdmin.purgeQueue(MessagingConstants.SEARCH_INDEX_QUEUE, false);
        amqpAdmin.purgeQueue(MessagingConstants.SEARCH_INDEX_DLQ, false);
        amqpAdmin.purgeQueue(MessagingConstants.NOTIFICATION_QUEUE, false);
        amqpAdmin.purgeQueue(MessagingConstants.NOTIFICATION_DLQ, false);
    }

    @AfterEach
    void resumeBroker() {
        listenerRegistry.start();
        Boolean paused = RABBIT.getDockerClient().inspectContainerCmd(RABBIT.getContainerId())
                .exec().getState().getPaused();
        if (Boolean.TRUE.equals(paused)) {
            RABBIT.getDockerClient().unpauseContainerCmd(RABBIT.getContainerId()).exec();
        }
    }

    @Test
    void usesRabbitPublisherAndDeclaresDurableQueuesWithDeadLetterQueues() {
        assertThat(eventPublisher).isInstanceOf(RabbitDomainEventPublisher.class);
        for (String queue : new String[] { MessagingConstants.SEARCH_INDEX_QUEUE, MessagingConstants.SEARCH_INDEX_DLQ,
                MessagingConstants.NOTIFICATION_QUEUE, MessagingConstants.NOTIFICATION_DLQ }) {
            assertThat(amqpAdmin.getQueueInfo(queue)).as("Hàng đợi %s phải được khai báo", queue).isNotNull();
        }
        assertThat(amqpAdmin.getQueueInfo(MessagingConstants.SEARCH_INDEX_QUEUE).getConsumerCount()).isPositive();
    }

    @Test
    void uploadIsIndexedAsynchronouslyThroughTheBroker() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai bat dong bo");

        mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nghiên cứu photovoltaic")))
                .andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(luceneSearch("photovoltaic")).containsExactly(project.getId()));
    }

    @Test
    void eventsWaitDurablyInQueueWhileConsumerIsDownAndAreProcessedWhenItReturns() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai cho xu ly");
        listenerRegistry.stop(); // consumer tạm dừng (ví dụ đang triển khai lại)

        mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nghiên cứu hydropower")))
                .andExpect(status().isOk());

        // Request đã trả về; sự kiện nằm chờ an toàn trong hàng đợi, chưa được lập chỉ mục.
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(
                amqpAdmin.getQueueInfo(MessagingConstants.SEARCH_INDEX_QUEUE).getMessageCount()).isEqualTo(1));
        assertThat(luceneSearch("hydropower")).isEmpty();

        listenerRegistry.start();
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(luceneSearch("hydropower")).containsExactly(project.getId()));
    }

    @Test
    void approvingProjectSendsNotificationToLeaderThroughTheBroker() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        TestUser other = createLecturer("giang_vien_khac");
        Project project = createProject(owner, "De tai can duyet");

        mockMvc.perform(as(admin, patch("/api/admin/projects/{id}/status", project.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONGOING\"}"))
                .andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                mockMvc.perform(as(owner, get("/api/notifications/me/unread-count")))
                        .andExpect(jsonPath("$.unread").value(1)));

        String body = mockMvc.perform(as(owner, get("/api/notifications/me")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("PROJECT_STATUS_CHANGED"))
                .andExpect(jsonPath("$[0].projectId").value(project.getId()))
                .andReturn().getResponse().getContentAsString();
        long notificationId = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body).get(0).get("id").asLong();

        // Người khác không đọc được / không đánh dấu được thông báo của chủ nhiệm
        mockMvc.perform(as(other, get("/api/notifications/me"))).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(as(other, patch("/api/notifications/{id}/read", notificationId)))
                .andExpect(status().isForbidden());

        mockMvc.perform(as(owner, patch("/api/notifications/{id}/read", notificationId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.read").value(true));
        mockMvc.perform(as(owner, get("/api/notifications/me/unread-count"))).andExpect(jsonPath("$.unread").value(0));
    }

    @Test
    void finalSubmissionCompletesProjectAndSearchIndexReflectsNewStatus() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai nghiem thu quasar");
        mockMvc.perform(as(admin, patch("/api/admin/projects/{id}/status", project.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ONGOING\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(as(owner, post("/api/projects/{id}/submissions", project.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"summaryReport\":\"Bao cao tong ket\"}"))
                .andExpect(status().is2xxSuccessful());

        // Lọc theo trạng thái chạy trên Lucene: chỉ mục phải được cập nhật sang COMPLETED qua broker.
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                mockMvc.perform(as(admin, get("/api/admin/projects").param("keyword", "quasar")
                                .param("status", "COMPLETED")))
                        .andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].id").value(project.getId())));
        mockMvc.perform(as(admin, get("/api/admin/projects").param("keyword", "quasar").param("status", "ONGOING")))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void poisonMessageIsRetriedThenMovedToDeadLetterQueueWithoutBlockingOthers() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai sau tin loi");

        // Tin nhắn không hợp lệ: consumer ném lỗi ở mọi lần thử.
        rabbitTemplate.convertAndSend(MessagingConstants.EVENTS_EXCHANGE, MessagingConstants.SEARCH_INDEX_ROUTING_KEY,
                new SearchIndexEvent(null, null));
        mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nghiên cứu geothermal")))
                .andExpect(status().isOk());

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(
                amqpAdmin.getQueueInfo(MessagingConstants.SEARCH_INDEX_DLQ).getMessageCount()).isEqualTo(1));
        // Tin nhắn hợp lệ phía sau vẫn được xử lý bình thường
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(luceneSearch("geothermal")).containsExactly(project.getId()));
        assertThat(amqpAdmin.getQueueInfo(MessagingConstants.SEARCH_INDEX_QUEUE).getMessageCount()).isZero();
    }

    @Test
    void whenBrokerHangsEventsAreHandledSynchronouslyInsteadOfBeingLost() throws Exception {
        TestUser owner = createLecturer("chu_nhiem");
        Project project = createProject(owner, "De tai broker treo");

        RABBIT.getDockerClient().pauseContainerCmd(RABBIT.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            mockMvc.perform(uploadRequest(owner, project.getId(), docx("a.docx", "Nghiên cứu superconductor")))
                    .andExpect(status().isOk());
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;
            // Request không chờ broker (trước khi sửa: bị treo ~136 giây chờ RPC tới broker treo).
            assertThat(elapsedMs).as("Thời gian phản hồi khi broker treo (ms)").isLessThan(3_000);
            // Broker không xác nhận -> luồng gửi xử lý trực tiếp: sự kiện không bị mất.
            await().atMost(Duration.ofSeconds(30))
                    .untilAsserted(() -> assertThat(luceneSearch("superconductor")).containsExactly(project.getId()));
        } finally {
            RABBIT.getDockerClient().unpauseContainerCmd(RABBIT.getContainerId()).exec();
        }
    }
}
