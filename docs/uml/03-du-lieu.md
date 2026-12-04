# 3. Thiết kế dữ liệu

Nguồn: lược đồ `src/main/resources/database/quanlihoso-with-council-attachment.sql`, các tệp `migrate-v2-*.sql`, `migrate-v3-*.sql`
và các lớp `@Entity`. Bảng `notifications` do Hibernate tạo (`ddl-auto=update`) từ lớp `Notification`.

## 3.1. Sơ đồ thực thể – quan hệ (ERD)

```mermaid
erDiagram
    roles ||--o{ accounts : "phân quyền"
    accounts ||--o| lecturers : "hồ sơ"
    lecturers ||--o{ projects : "chủ nhiệm (leader_id)"
    lecturers ||--o{ project_members : "tham gia"
    projects ||--o{ project_members : "có thành viên"
    projects ||--o{ project_reports : "báo cáo tiến độ"
    projects ||--o| project_submissions : "hồ sơ nghiệm thu"
    lecturers ||--o{ papers : "tác giả (creator_id)"
    projects ||--o{ attachments : "minh chứng"
    papers ||--o{ attachments : "minh chứng"
    councils ||--o{ council_members : "gồm"
    lecturers ||--o{ council_members : "là thành viên"
    councils ||--o{ council_assignments : "được giao"
    projects ||--o{ council_assignments : "được đánh giá bởi"
    councils ||--o{ council_evaluations : "chấm"
    projects ||--o{ council_evaluations : "nhận điểm"
    lecturers ||--o{ council_evaluations : "người chấm (evaluator_id)"
    lecturers ||--o{ notifications : "nhận"
    projects |o..o{ notifications : "liên quan (project_id, không FK)"

    roles {
        int id PK
        varchar role_name UK "ADMIN | LECTURER"
    }
    accounts {
        int id PK
        varchar username UK
        varchar password "BCrypt"
        varchar email UK
        int role_id FK
        tinyint is_active
        timestamp created_at
    }
    lecturers {
        int id PK
        int account_id FK "UNIQUE"
        varchar full_name
        varchar academic_rank
        varchar academic_degree
        varchar faculty
        text research_direction
        timestamp updated_at
    }
    projects {
        int id PK
        varchar title
        text objective
        text expected_product
        decimal estimated_budget
        decimal approved_budget
        enum status "PENDING|ONGOING|COMPLETED|REJECTED"
        varchar rejection_reason
        varchar faculty
        int leader_id FK
        timestamp created_at
    }
    project_members {
        int project_id PK, FK
        int lecturer_id PK, FK
    }
    project_reports {
        int id PK
        int project_id FK
        int progress_percentage
        text report_content
        timestamp submitted_at
    }
    project_submissions {
        int id PK
        int project_id FK "UNIQUE"
        text summary_report
        timestamp submitted_at
    }
    papers {
        int id PK
        varchar title
        varchar journal_name
        int publication_year
        varchar issn_isbn
        enum journal_ranking "SCOPUS|ISI|DOMESTIC"
        enum status "PENDING|APPROVED|REJECTED"
        int creator_id FK
        varchar rejection_reason
        timestamp created_at
    }
    attachments {
        int id PK
        varchar file_name
        varchar file_path "tên lưu UUID"
        enum file_type "PROJECT_PROPOSAL|PROJECT_FINAL|PAPER_EVIDENCE"
        int project_id FK "CASCADE"
        int paper_id FK "CASCADE"
        timestamp uploaded_at
        longtext extracted_text "nội dung Tika"
        varchar extraction_status
        varchar extraction_message
        datetime extracted_at
    }
    councils {
        int id PK
        varchar name
        varchar status "mặc định ACTIVE"
        timestamp created_at
    }
    council_members {
        int council_id PK, FK
        int lecturer_id PK, FK
        enum position "CHAIRMAN|SECRETARY|REVIEWER"
    }
    council_assignments {
        int id PK
        int council_id FK
        int project_id FK
        timestamp assigned_at
    }
    council_evaluations {
        int id PK
        int council_id FK
        int project_id FK
        int evaluator_id FK
        decimal score
        enum grade "EXCELLENT|GOOD|PASSED|FAILED"
        text meeting_minutes
        timestamp evaluated_at
    }
    notifications {
        bigint id PK
        int recipient_lecturer_id "INDEX(recipient, is_read)"
        varchar type
        varchar title
        varchar message
        int project_id
        boolean is_read
        datetime created_at
    }
```

### Ràng buộc toàn vẹn đáng chú ý

| Ràng buộc | Mục đích |
|---|---|
| `council_evaluations` UNIQUE (`council_id`, `project_id`, `evaluator_id`) | Mỗi thành viên chỉ chấm một đề tài một lần trong một hội đồng |
| `project_submissions.project_id` UNIQUE | Mỗi đề tài chỉ có một hồ sơ nghiệm thu |
| `attachments` → `projects`/`papers` ON DELETE CASCADE | Xóa đề tài/bài báo thì xóa bản ghi minh chứng; tệp trên đĩa được dọn sau commit |
| Khóa chính kép `project_members`, `council_members` | Không trùng thành viên |

## 3.2. Sơ đồ lớp miền (Domain Class Diagram)

```mermaid
classDiagram
    direction LR
    class Role {
        Integer id
        String roleName
    }
    class Account {
        Integer id
        String username
        String password
        String email
        Boolean isActive
    }
    class Lecturer {
        Integer id
        String fullName
        String academicRank
        String academicDegree
        String faculty
        String researchDirection
    }
    class Project {
        Integer id
        String title
        String objective
        String expectedProduct
        BigDecimal estimatedBudget
        BigDecimal approvedBudget
        ProjectStatus status
        String rejectionReason
        String faculty
        LocalDateTime createdAt
    }
    class ProjectMember {
        ProjectMemberId id
    }
    class ProjectReport {
        Integer id
        Integer progressPercentage
        String reportContent
        LocalDateTime submittedAt
    }
    class ProjectSubmission {
        Integer id
        String summaryReport
        LocalDateTime submittedAt
    }
    class Paper {
        Integer id
        String title
        String journalName
        Integer publicationYear
        String issnIsbn
        JournalRanking journalRanking
        PaperStatus status
        Integer creatorId
        String rejectionReason
    }
    class Attachment {
        Long id
        String fileName
        String filePath
        AttachmentType fileType
        Long projectId
        Long paperId
        String extractedText
        ExtractionStatus extractionStatus
        String extractionMessage
        LocalDateTime extractedAt
    }
    class Council {
        Integer id
        String name
        String status
    }
    class CouncilMember {
        Integer councilId
        Integer lecturerId
        CouncilRole position
    }
    class CouncilAssignment {
        Integer id
        Integer councilId
        Integer projectId
    }
    class CouncilEvaluation {
        Integer id
        Integer councilId
        Integer projectId
        Integer evaluatorId
        BigDecimal score
        EvaluationLevel grade
        String meetingMinutes
    }
    class Notification {
        Long id
        Integer recipientLecturerId
        String type
        String title
        String message
        Integer projectId
        boolean read
    }

    class ProjectStatus {
        <<enumeration>>
        PENDING
        ONGOING
        COMPLETED
        REJECTED
    }
    class PaperStatus {
        <<enumeration>>
        PENDING
        APPROVED
        REJECTED
    }
    class ExtractionStatus {
        <<enumeration>>
        SUCCESS
        TRUNCATED
        NO_TEXT
        FAILED
        REJECTED
        TIMEOUT
        PENDING
    }

    Account "*" --> "1" Role
    Lecturer "0..1" --> "1" Account
    Project "*" --> "1" Lecturer : leader
    Project "1" *-- "*" ProjectMember : members
    ProjectMember "*" --> "1" Lecturer
    Project "1" *-- "*" ProjectReport : reports
    Project "1" *-- "0..1" ProjectSubmission : submission
    Paper "*" ..> "1" Lecturer : creatorId
    Attachment "*" ..> "0..1" Project : projectId
    Attachment "*" ..> "0..1" Paper : paperId
    Council "1" *-- "*" CouncilMember
    CouncilMember "*" ..> "1" Lecturer : lecturerId
    CouncilAssignment "*" ..> "1" Council
    CouncilAssignment "*" ..> "1" Project
    CouncilEvaluation "*" ..> "1" Council
    CouncilEvaluation "*" ..> "1" Project
    CouncilEvaluation "*" ..> "1" Lecturer : evaluatorId
    Notification "*" ..> "1" Lecturer : recipientLecturerId
    Project ..> ProjectStatus
    Paper ..> PaperStatus
    Attachment ..> ExtractionStatus
```

> Mũi tên liền là quan hệ JPA (`@ManyToOne`, `@OneToMany`, `@OneToOne`); mũi tên đứt là tham chiếu bằng khóa ngoại kiểu số
> (ví dụ `Paper.creatorId`, `Attachment.projectId`), không ánh xạ đối tượng.

## 3.3. Lược đồ tài liệu trong chỉ mục Lucene

Mỗi đề tài là một `Document` (`ProjectLuceneDocumentMapper`, tên trường ở `ProjectLuceneFieldNames`):

| Nhóm trường | Nội dung | Kiểu |
|---|---|---|
| Định danh | `id` | `StringField`, lưu; dùng làm khóa cập nhật/xóa |
| Văn bản tìm kiếm | `title`, `objective`, `expectedProduct`, `attachmentContent` (nội dung tệp đính kèm) | `TextField` |
| Văn bản đã bỏ dấu | `titleNormalized`, `objectiveNormalized`, `expectedProductNormalized`, `attachmentContentNormalized` | `TextField` (qua `VietnameseTextNormalizer`) – cho phép gõ không dấu và tìm mờ |
| Lọc | `status`, `faculty` | `StringField` |
| Khoảng số | `estimatedBudget`, `approvedBudget` | `LongPoint` (truy vấn khoảng) |
