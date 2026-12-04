# 2. Kiến trúc hệ thống

## 2.1. Kiến trúc tổng thể (phân tầng + hướng sự kiện)

Backend là một ứng dụng Spring Boot 3 nguyên khối, chia **theo miền nghiệp vụ** (`auth`, `lecturer`, `project`, `paper`,
`council`, `attachment`, `search`, `notification`, `dashboard`). Mỗi miền có các tầng
`controller → service → repository → entity`. Công việc tốn thời gian hoặc không cần phản hồi ngay
(cập nhật chỉ mục Lucene, tạo thông báo) được tách ra thành **sự kiện miền** và gửi qua RabbitMQ.

```mermaid
flowchart TB
    FE["Frontend React (Vercel)"]

    subgraph BE["Backend Spring Boot :8082"]
        direction TB
        SEC["Tầng bảo mật<br/>CORS · JwtAuthenticationFilter · @PreAuthorize<br/>ProjectAccessService · AttachmentAccessService"]
        CTL["Tầng Controller (REST)<br/>Auth · Profile · Project · AdminProject · Paper<br/>Council · Attachment · Dashboard · Notification · Account"]
        SVC["Tầng Service (nghiệp vụ, @Transactional)"]
        EVT["Messaging<br/>DomainEventPublisher<br/>(Rabbit / Direct)"]
        CON["Consumer<br/>DomainEventListeners<br/>→ SearchIndexEventHandler<br/>→ NotificationEventHandler"]
        TIKA["DocumentTextExtractorService<br/>(Apache Tika + giới hạn tài nguyên)"]
        LUC["ProjectSearchIndexService<br/>(Apache Lucene)"]
        REPO["Tầng Repository (Spring Data JPA)"]
        SEC --> CTL --> SVC
        SVC --> REPO
        SVC --> TIKA
        SVC -- "sau commit" --> EVT
        CON --> LUC
        CON --> REPO
        SVC -- "tìm kiếm" --> LUC
    end

    MYSQL[("MySQL 8<br/>dữ liệu nghiệp vụ")]
    REDIS[("Redis<br/>cache dashboard")]
    MQ{{"RabbitMQ<br/>exchange qlhs.events"}}
    FS[["Ổ đĩa<br/>./uploads"]]
    IDX[["Chỉ mục Lucene<br/>./data/lucene/projects"]]

    FE -- "HTTPS / JSON + JWT" --> SEC
    REPO --> MYSQL
    SVC -. "@Cacheable" .-> REDIS
    EVT -- "publish + confirm" --> MQ
    MQ -- "consume" --> CON
    SVC --> FS
    LUC --> IDX
```

### Nguyên tắc thiết kế

| Nguyên tắc | Hiện thực trong mã |
|---|---|
| Nhất quán giữa CSDL và tài nguyên ngoài | Sự kiện chỉ được phát **sau khi transaction commit** (`TransactionCallbacks.afterCommit`); tệp đã ghi bị xóa khi rollback (`afterRollback`) |
| Không làm chậm request | `RabbitDomainEventPublisher` gửi trên luồng nền riêng; consumer cập nhật chỉ mục bất đồng bộ |
| Không mất sự kiện | Hàng đợi durable, publisher confirm, retry 3 lần, sau đó chuyển sang DLQ; broker lỗi → xử lý trực tiếp + circuit breaker 30 giây |
| Suy giảm có kiểm soát | Lucene lỗi → tự dựng lại chỉ mục → nếu vẫn lỗi thì tìm bằng MySQL; Redis lỗi → bỏ qua cache (`CacheErrorHandler`); MySQL lỗi → 503 |
| Phân quyền theo đối tượng | Ngoài vai trò (`ADMIN`/`LECTURER`), kiểm tra quyền sở hữu: chủ nhiệm, thành viên, tác giả, thành viên hội đồng |
| Có thể tắt hạ tầng phụ | `app.messaging.rabbitmq.enabled=false` (mặc định) → `DirectDomainEventPublisher` xử lý đồng bộ, không cần RabbitMQ |

## 2.2. Sơ đồ gói (package)

```mermaid
flowchart LR
    subgraph common["common"]
        cfg["config · security<br/>exception · utils"]
    end
    auth["auth"] --> common
    lecturer["lecturer"] --> auth
    project["project"] --> lecturer
    paper["paper"] --> lecturer
    council["council"] --> project
    council --> lecturer
    attachment["attachment"] --> project
    attachment --> paper
    attachment --> council
    search["search"] --> project
    search --> attachment
    messaging["messaging"] --> search
    messaging --> notification["notification"]
    project --> messaging
    attachment --> messaging
    dashboard["dashboard"] --> project
    dashboard --> paper
    notification --> lecturer
```

> `attachment` dùng `council` để cho phép thành viên hội đồng được phân công **xem** minh chứng của đề tài họ chấm.

## 2.3. Sơ đồ thành phần RabbitMQ (topology)

```mermaid
flowchart LR
    P["RabbitDomainEventPublisher<br/>(publisher confirm, timeout 3s)"]
    X{{"qlhs.events<br/>topic, durable"}}
    Q1[["qlhs.search-index<br/>durable"]]
    Q2[["qlhs.notification<br/>durable"]]
    DLX{{"qlhs.events.dlx<br/>direct"}}
    D1[["qlhs.search-index.dlq"]]
    D2[["qlhs.notification.dlq"]]
    C1["@RabbitListener<br/>SearchIndexEventHandler"]
    C2["@RabbitListener<br/>NotificationEventHandler"]

    P -- "search.project" --> X
    P -- "notification.lecturer" --> X
    X -- "search.project" --> Q1
    X -- "notification.lecturer" --> Q2
    Q1 --> C1
    Q2 --> C2
    Q1 -. "lỗi sau 3 lần thử" .-> DLX
    Q2 -. "lỗi sau 3 lần thử" .-> DLX
    DLX --> D1
    DLX --> D2
```

| Thành phần | Cấu hình |
|---|---|
| Định dạng tin nhắn | JSON (`Jackson2JsonMessageConverter`), chỉ chứa ID; consumer đọc dữ liệu mới nhất từ MySQL nên xử lý lặp lại an toàn (idempotent) |
| Retry phía consumer | 3 lần, chờ 1s rồi 2s (`spring.rabbitmq.listener.simple.retry.*`), sau đó reject → DLQ |
| Prefetch | 10 |
| Timeout | kết nối 3s, RPC kênh 3s, heartbeat 10s |

## 2.4. Sơ đồ triển khai (Deployment)

Tương ứng với [docker-compose.yml](../../docker-compose.yml).

```mermaid
flowchart TB
    subgraph Client["Máy người dùng"]
        BR["Trình duyệt"]
    end
    subgraph Vercel["Vercel"]
        FEA["Frontend React (tĩnh)"]
    end
    subgraph Host["Máy chủ / Docker Compose"]
        direction TB
        subgraph C1["container backend"]
            APP["quan-ly-ho-so-backend.jar<br/>Java 17 · cổng 8082"]
            V1[("volume uploads<br/>/app/uploads")]
            V2[("volume lucene-index<br/>/app/data/lucene/projects")]
        end
        subgraph C2["container mysql:8.0.36"]
            DB[("quan_ly_ho_so<br/>3306 (ngoài: 3307)")]
        end
        subgraph C3["container rabbitmq:3.13-management"]
            RMQ["AMQP 5672<br/>Quản trị 15672"]
        end
        subgraph C4["container redis:7"]
            RD["6379 (ngoài: 6380)"]
        end
    end

    BR -- "HTTPS" --> FEA
    BR -- "REST + JWT" --> APP
    APP -- "JDBC" --> DB
    APP -- "AMQP" --> RMQ
    APP -- "RESP" --> RD
    APP --- V1
    APP --- V2
```

| Nút | Ghi chú |
|---|---|
| backend | Phụ thuộc mysql, rabbitmq (chờ healthcheck) và redis |
| mysql | Tự nạp lược đồ từ `src/main/resources/database/quanlihoso-with-council-attachment.sql` |
| Volume | `uploads` và `lucene-index` giữ được tệp và chỉ mục qua các lần khởi động lại; chỉ mục mất vẫn tự dựng lại khi khởi động (`LuceneIndexStartupVerifier`) |
