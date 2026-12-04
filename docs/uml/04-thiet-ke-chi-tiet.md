# 4. Thiết kế chi tiết (sơ đồ lớp theo thành phần)

## 4.1. Quản lý minh chứng và trích xuất văn bản (Apache Tika)

```mermaid
classDiagram
    direction LR
    class AttachmentController {
        +upload(file, fileType, projectId, paperId) AttachmentResponse
        +view(id) Resource
        +download(id) Resource
        +extractedText(id) AttachmentExtractedTextResponse
        +byProject(projectId) List
        +byPaper(paperId) List
        +delete(id)
    }
    class AttachmentService {
        -Path uploadDir
        +uploadFile(file, type, projectId, paperId) AttachmentResponse
        +getAttachmentForView(id) Attachment
        +loadFile(attachment) Resource
        +getExtractedText(id) AttachmentExtractedTextResponse
        +findByProjectId(projectId) List
        +findByPaperId(paperId) List
        +delete(id)
        +applyExtraction(attachment, result)$
        +needsExtraction(attachment)$ boolean
        -validateFile(file)
        -cleanFileName(name) String
        -reindexProjectIfPresent(projectId)
        -deleteQuietly(path)
    }
    class AttachmentAccessService {
        +checkCanView(attachment)
        +checkCanModify(attachment)
        +checkCanView(projectId, paperId)
        +checkCanModify(projectId, paperId)
        -canAccessProject(projectId, lecturerId, readOnly) boolean
        -canAccessPaper(paperId, lecturerId) boolean
    }
    class DocumentTextExtractorService {
        -ExtractionLimits limits
        +detectMimeType(in, fileName) String
        +isSupportedDocument(fileName, mime) boolean
        +extract(path) ExtractionResult
        -precheckPdf(path) ExtractionResult
        -precheckDocx(path, size) ExtractionResult
        -parseWithTika(path, name, isPdf) ExtractionResult
        -sanitizeExtractedText(raw) String
    }
    class ExtractionLimits {
        <<record>>
        int maxChars = 100000
        int maxPdfPages = 500
        long maxDocxUncompressedBytes = 100MB
        int maxDocxEntries
        int maxCompressionRatio
        long timeoutMillis
        boolean ocrEnabled
        String ocrLanguage
        +defaults()$ ExtractionLimits
    }
    class ExtractionResult {
        <<record>>
        ExtractionStatus status
        String text
        String message
        +success(text)$
        +truncated(text, limit)$
        +noText(msg)$
        +failed(msg)$
        +rejected(msg)$
        +timeout(ms)$
        +isAcceptable() boolean
    }
    class TransactionCallbacks {
        <<utility>>
        +afterCommit(Runnable)$
        +afterRollback(Runnable)$
    }
    class AttachmentRepository {
        <<interface>>
    }
    class DomainEventPublisher {
        <<interface>>
        +publish(SearchIndexEvent)
        +publish(NotificationEvent)
    }

    AttachmentController --> AttachmentService
    AttachmentService --> AttachmentAccessService : kiểm tra quyền
    AttachmentService --> DocumentTextExtractorService : trích xuất
    AttachmentService --> AttachmentRepository
    AttachmentService --> DomainEventPublisher : sau commit
    AttachmentService ..> TransactionCallbacks
    DocumentTextExtractorService --> ExtractionLimits
    DocumentTextExtractorService ..> ExtractionResult : tạo
    AttachmentAccessService ..> ProjectMemberRepository : thành viên đề tài
    AttachmentAccessService ..> CurrentUserService
    AttachmentAccessService ..> CouncilAssignmentRepository : thành viên hội đồng được xem
```

> Giá trị mặc định đầy đủ: xem hằng `DEFAULT_*` trong `ExtractionLimits`; có thể ghi đè bằng `app.attachment.extraction.*`.

**Quy tắc phân quyền (`AttachmentAccessService`)**

| Đối tượng | Xem | Sửa / tải lên / xóa |
|---|---|---|
| `ADMIN` | ✔ | ✔ |
| Chủ nhiệm, thành viên đề tài | ✔ | ✔ |
| Thành viên hội đồng được phân công đề tài | ✔ | ✘ |
| Tác giả bài báo | ✔ (bài của mình) | ✔ (bài của mình) |
| Giảng viên khác | ✘ (403) | ✘ (403) |

## 4.2. Tìm kiếm toàn văn (Apache Lucene)

```mermaid
classDiagram
    direction LR
    class AdminProjectController {
        +search(keyword, status, faculty, budgets) List
        +rebuildSearchIndex() ProjectSearchIndexRebuildResponse
        +updateStatus(id, request)
        +updateBudget(id, request)
    }
    class ProjectService {
        <<interface>>
        +searchProjects(status, faculty, keyword, budgets) List
    }
    class ProjectServiceImpl {
        -hasLuceneCriteria(criteria) boolean
        -loadProjectsByIdsPreservingOrder(ids) List
        -fallbackSearchProjects(criteria) List
    }
    class ProjectSearchIndexService {
        <<interface>>
        +rebuildIndex() ProjectSearchIndexRebuildResponse
        +indexProject(project)
        +deleteProject(projectId)
        +searchProjectIds(criteria) List~Integer~
        +verifyAndRepairIndex() boolean
    }
    class ProjectSearchIndexServiceImpl {
        -Directory directory
        -Analyzer analyzer
        -ReentrantLock writeLock
        -searchOnce(criteria) List
        -buildQuery(criteria) Query
        -buildFuzzyQuery(field, token) Query
        -buildBudgetRangeQuery(field, min, max) Query
        -loadAttachmentsText(projectId) String
        -resolveAttachmentText(attachment) String
        -wipeIndexDirectory()
    }
    class ProjectLuceneDocumentMapper {
        +toDocument(project, attachmentContent) Document
        +toBudgetLong(budget) Long
    }
    class VietnameseTextNormalizer {
        <<utility>>
        +normalize(text)$ String
    }
    class LuceneIndexStartupVerifier {
        +verifyIndexOnStartup()
    }
    class ProjectSearchCriteria {
        keyword
        status
        faculty
        min/max estimatedBudget
        min/max approvedBudget
    }

    AdminProjectController --> ProjectService
    ProjectService <|.. ProjectServiceImpl
    ProjectServiceImpl --> ProjectSearchIndexService : tìm kiếm
    ProjectServiceImpl --> ProjectRepository : dự phòng MySQL
    ProjectSearchIndexService <|.. ProjectSearchIndexServiceImpl
    ProjectSearchIndexServiceImpl --> ProjectLuceneDocumentMapper
    ProjectSearchIndexServiceImpl --> AttachmentRepository : nội dung tệp
    ProjectSearchIndexServiceImpl ..> DocumentTextExtractorService : trích xuất bù
    ProjectLuceneDocumentMapper ..> VietnameseTextNormalizer
    ProjectSearchIndexServiceImpl ..> VietnameseTextNormalizer
    LuceneIndexStartupVerifier --> ProjectSearchIndexService : verifyAndRepairIndex()
    ProjectServiceImpl ..> ProjectSearchCriteria
```

## 4.3. Truyền thông điệp (RabbitMQ) và thông báo

```mermaid
classDiagram
    direction TB
    class DomainEventPublisher {
        <<interface>>
        +publish(SearchIndexEvent)
        +publish(NotificationEvent)
    }
    class DirectDomainEventPublisher
    note for DirectDomainEventPublisher "Mặc định khi app.messaging.rabbitmq.enabled=false"
    note for RabbitDomainEventPublisher "Bật khi app.messaging.rabbitmq.enabled=true"
    class RabbitDomainEventPublisher {
        -RabbitTemplate rabbitTemplate
        -ThreadPoolExecutor sender
        -long brokerUnavailableUntil
        -dispatch(routingKey, event, fallback)
        -sendOrHandleDirectly(routingKey, event, fallback)
        -sendConfirmed(routingKey, event)
        +resetCircuitBreaker()
        +destroy()
    }
    class RabbitMqConfig {
        +jacksonMessageConverter(objectMapper) MessageConverter
        +messagingTopology() Declarables
    }
    class DomainEventListeners {
        +onSearchIndexEvent(SearchIndexEvent)
        +onNotificationEvent(NotificationEvent)
    }
    class SearchIndexEventHandler {
        +handle(event)
        +handleSafely(event)
    }
    class NotificationEventHandler {
        +handle(event)
        +handleSafely(event)
    }
    class SearchIndexEvent {
        <<record>>
        Action action
        Integer projectId
        +upsert(id)$
        +delete(id)$
    }
    class NotificationEvent {
        <<record>>
        Integer recipientLecturerId
        String type
        String title
        String message
        Integer projectId
    }
    class NotificationService {
        +create(event) Notification
        +getMyNotifications() List
        +countMyUnread() long
        +markAsRead(id) NotificationResponse
    }
    class NotificationController {
        +GET /api/notifications/me
        +GET /api/notifications/me/unread-count
        +PATCH /api/notifications/id/read
    }

    DomainEventPublisher <|.. DirectDomainEventPublisher
    DomainEventPublisher <|.. RabbitDomainEventPublisher
    DirectDomainEventPublisher --> SearchIndexEventHandler
    DirectDomainEventPublisher --> NotificationEventHandler
    RabbitDomainEventPublisher --> SearchIndexEventHandler : dự phòng khi broker lỗi
    RabbitDomainEventPublisher --> NotificationEventHandler : dự phòng khi broker lỗi
    DomainEventListeners --> SearchIndexEventHandler
    DomainEventListeners --> NotificationEventHandler
    SearchIndexEventHandler --> ProjectSearchIndexService
    SearchIndexEventHandler --> ProjectRepository
    NotificationEventHandler --> NotificationService
    NotificationController --> NotificationService
    ProjectServiceImpl --> DomainEventPublisher
    AttachmentService --> DomainEventPublisher
    RabbitDomainEventPublisher ..> SearchIndexEvent
    RabbitDomainEventPublisher ..> NotificationEvent
```

**Mẫu thiết kế được dùng**

| Mẫu | Ở đâu | Lý do |
|---|---|---|
| Strategy + cấu hình có điều kiện | `DomainEventPublisher` với 2 hiện thực, chọn bằng `@ConditionalOnProperty` | Chạy được cả khi không có RabbitMQ |
| Transactional outbox (rút gọn) | `TransactionCallbacks.afterCommit` | Không phát sự kiện cho dữ liệu bị rollback |
| Circuit breaker | `RabbitDomainEventPublisher.brokerUnavailableUntil` | Broker sự cố không làm dồn ứ, không treo request |
| Idempotent consumer | Sự kiện chỉ chứa ID; handler đọc lại MySQL | Xử lý lặp (retry, gửi lại) cho cùng kết quả |
| Dead-letter queue | `qlhs.*.dlq` | Tin lỗi không chặn hàng đợi, vẫn giữ để điều tra |

## 4.4. Bảo mật

```mermaid
classDiagram
    direction LR
    class SecurityConfig {
        +securityFilterChain(http) SecurityFilterChain
        +corsConfigurationSource() CorsConfigurationSource
    }
    class JwtAuthenticationFilter {
        #doFilterInternal(req, res, chain)
    }
    class JwtService {
        +generateToken(userDetails) String
        +extractUsername(token) String
        +isTokenValid(token, userDetails) boolean
    }
    class ApplicationConfig {
        +userDetailsService() UserDetailsService
        +authenticationProvider() AuthenticationProvider
        +passwordEncoder() PasswordEncoder
        +authenticationManager(config) AuthenticationManager
    }
    class CurrentUserService {
        +getCurrentAccount() Account
    }
    class ProjectAccessService {
        +assertCanView(project)
    }
    class GlobalExceptionHandler {
        +handleBusinessException() 400
        +handleValidation() 400
        +handleAccessDenied() 403
        +handleNotFound() 404
        +handleDatabaseUnavailable() 503
        +handleException() 500 thông điệp chung
    }
    SecurityConfig --> JwtAuthenticationFilter
    JwtAuthenticationFilter --> JwtService
    JwtAuthenticationFilter --> ApplicationConfig : UserDetailsService
    ProjectAccessService --> CurrentUserService
    AttachmentAccessService --> CurrentUserService
```

> Chữ ký phương thức trong sơ đồ 4.4 được rút gọn để dễ đọc; tên lớp và trách nhiệm khớp với mã nguồn.
