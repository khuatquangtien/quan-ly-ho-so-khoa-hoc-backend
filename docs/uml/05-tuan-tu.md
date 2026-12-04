# 5. Sơ đồ tuần tự (Sequence)

## 5.1. Đăng nhập và xác thực mỗi request bằng JWT

```mermaid
sequenceDiagram
    autonumber
    actor U as Người dùng
    participant AC as AuthController
    participant AS as AuthService
    participant AM as AuthenticationManager
    participant DB as MySQL
    participant JS as JwtService
    participant F as JwtAuthenticationFilter
    participant C as Controller nghiệp vụ

    U->>AC: POST /api/auth/login {username, password}
    AC->>AS: authenticate(request)
    AS->>AM: authenticate(username, password)
    AM->>DB: tìm tài khoản theo username
    DB-->>AM: Account (mật khẩu BCrypt, is_active)
    alt sai mật khẩu hoặc tài khoản bị khóa
        AM-->>U: 401/403
    else hợp lệ
        AS->>JS: generateToken(account)
        JS-->>AS: JWT (HS256, có hạn dùng)
        AS-->>U: 200 {token, role}
    end

    Note over U,C: Các request sau
    U->>F: GET /api/... (Authorization: Bearer JWT)
    F->>JS: extractUsername(jwt)
    alt token sai chữ ký / hết hạn
        F-->>C: không gắn Authentication → Spring Security trả 401/403
    else token đúng
        F->>DB: loadUserByUsername (kiểm tra còn tồn tại, còn kích hoạt)
        alt MySQL sự cố
            F-->>U: 503 JSON có kiểm soát
        else
            F->>JS: isTokenValid(jwt, user)
            F->>C: SecurityContext có quyền ADMIN/LECTURER
            C->>C: @PreAuthorize + kiểm tra quyền theo đối tượng
            C-->>U: 200 / 403
        end
    end
```

## 5.2. Tải lên minh chứng → trích xuất (Tika) → lập chỉ mục qua RabbitMQ (Lucene)

```mermaid
sequenceDiagram
    autonumber
    actor GV as Giảng viên
    participant AC as AttachmentController
    participant AS as AttachmentService
    participant ACL as AttachmentAccessService
    participant TX as DocumentTextExtractorService
    participant FS as Ổ đĩa uploads
    participant DB as MySQL
    participant P as RabbitDomainEventPublisher
    participant MQ as RabbitMQ
    participant L as DomainEventListeners
    participant H as SearchIndexEventHandler
    participant IX as ProjectSearchIndexService (Lucene)

    GV->>AC: POST /api/attachments/upload (multipart)
    AC->>AS: uploadFile(file, type, projectId, paperId)
    Note over AS,DB: @Transactional bắt đầu
    AS->>ACL: checkCanModify(projectId, paperId)
    alt không phải chủ nhiệm/thành viên/admin
        ACL-->>GV: 403
    end
    AS->>TX: detectMimeType + isSupportedDocument
    alt đuôi giả mạo / định dạng không hỗ trợ
        AS-->>GV: 400
    end
    AS->>FS: ghi tệp (tên UUID)
    AS->>AS: đăng ký afterRollback → xóa tệp
    AS->>TX: extract(path)
    TX->>TX: kiểm tra trước (số trang PDF, ZIP bomb DOCX)
    TX->>TX: Tika parse trong luồng riêng, có timeout, giới hạn ký tự
    TX-->>AS: ExtractionResult
    alt REJECTED / TIMEOUT / FAILED
        AS->>FS: xóa tệp
        AS-->>GV: 400 + lý do
    end
    AS->>DB: INSERT attachments (extracted_text, extraction_status)
    AS->>AS: đăng ký afterCommit → publish(SearchIndexEvent.upsert)
    Note over AS,DB: COMMIT
    AS->>P: publish(SearchIndexEvent UPSERT, projectId)
    P-)P: đưa vào hàng đợi gửi (luồng nền)
    AS-->>GV: 200 AttachmentResponse

    par Bất đồng bộ
        P->>MQ: basicPublish(qlhs.events, search.project)
        MQ-->>P: confirm (ack)
        alt không xác nhận trong 3s / lỗi kết nối
            P->>H: handleSafely(event) (xử lý trực tiếp)
            P->>P: mở circuit breaker 30s
        end
        MQ->>L: deliver qlhs.search-index
        L->>H: handle(event)
        H->>DB: findById(projectId) (đọc dữ liệu mới nhất)
        H->>IX: indexProject(project)
        IX->>DB: đọc nội dung các tệp đính kèm
        IX->>IX: updateDocument(id) dưới writeLock
        alt lỗi xử lý
            MQ->>L: thử lại (1s, 2s) tối đa 3 lần
            MQ->>MQ: chuyển vào qlhs.search-index.dlq
        end
    end
```

## 5.3. Tìm kiếm đề tài: Lucene, tự phục hồi chỉ mục, dự phòng MySQL

```mermaid
sequenceDiagram
    autonumber
    actor AD as Quản trị viên
    participant C as AdminProjectController
    participant S as ProjectServiceImpl
    participant IX as ProjectSearchIndexServiceImpl
    participant DB as MySQL

    AD->>C: GET /api/admin/projects?keyword=nang luong&status=ONGOING
    C->>S: searchProjects(...)
    S->>S: kiểm tra khoảng kinh phí hợp lệ
    S->>IX: searchProjectIds(criteria)
    IX->>IX: phân tích từ khóa, bỏ dấu tiếng Việt
    IX->>IX: BooleanQuery: bản có dấu + bản bỏ dấu + Fuzzy, lọc status/khoa/kinh phí
    alt chỉ mục đọc được
        IX-->>S: danh sách id theo điểm liên quan
    else chỉ mục mất / hỏng (IOException)
        IX->>DB: đọc toàn bộ đề tài + nội dung tệp
        IX->>IX: rebuildIndex()
        IX->>IX: tìm lại một lần
        IX-->>S: danh sách id
    end
    alt Lucene vẫn lỗi (RuntimeException)
        S->>DB: lọc bằng MySQL (LIKE trên tiêu đề, mục tiêu, sản phẩm)
    else
        S->>DB: findAllById(ids), giữ thứ tự xếp hạng
    end
    S-->>AD: 200 danh sách đề tài
```

## 5.4. Duyệt đề tài và gửi thông báo cho chủ nhiệm

```mermaid
sequenceDiagram
    autonumber
    actor AD as Quản trị viên
    participant C as AdminProjectController
    participant S as ProjectServiceImpl
    participant DB as MySQL
    participant P as DomainEventPublisher
    participant MQ as RabbitMQ
    participant NH as NotificationEventHandler
    participant NS as NotificationService
    actor GV as Chủ nhiệm đề tài

    AD->>C: PATCH /api/admin/projects/{id}/status {status: ONGOING | REJECTED, reason}
    C->>S: updateProjectStatus(id, request)
    S->>S: validateAdminStatusTransition (chỉ PENDING → ONGOING/REJECTED)
    alt chuyển trạng thái không hợp lệ
        S-->>AD: 400
    end
    S->>DB: UPDATE projects SET status
    S->>S: afterCommit: SearchIndexEvent.upsert + NotificationEvent(leader)
    Note over S,DB: COMMIT
    S-->>AD: 200
    S->>P: publish(SearchIndexEvent), publish(NotificationEvent)
    P->>MQ: notification.lecturer
    MQ->>NH: deliver qlhs.notification
    NH->>NS: create(event)
    NS->>DB: INSERT notifications
    GV->>NS: GET /api/notifications/me/unread-count
    NS-->>GV: {"unread": 1}
    GV->>NS: PATCH /api/notifications/{id}/read
    NS->>NS: kiểm tra thông báo thuộc người gọi (khác → 403)
    NS-->>GV: 200 {read: true}
```

## 5.5. Nộp hồ sơ nghiệm thu

```mermaid
sequenceDiagram
    autonumber
    actor GV as Chủ nhiệm đề tài
    participant C as ProjectController
    participant S as ProjectSubmissionServiceImpl
    participant DB as MySQL
    participant P as DomainEventPublisher

    GV->>C: POST /api/projects/{id}/submissions {summaryReport}
    C->>S: submitFinalSubmission(id, request)
    S->>DB: tìm đề tài
    alt status ≠ ONGOING
        S-->>GV: 400
    else không phải chủ nhiệm
        S-->>GV: 403
    else đã nộp trước đó
        S-->>GV: 400 DuplicateSubmission
    end
    S->>DB: INSERT project_submissions, UPDATE projects SET status = COMPLETED
    Note over S,DB: COMMIT
    S->>P: publish(SearchIndexEvent.upsert) → chỉ mục cập nhật trạng thái COMPLETED
    S-->>GV: 200
```
