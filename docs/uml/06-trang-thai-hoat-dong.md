# 6. Sơ đồ trạng thái và sơ đồ hoạt động

## 6.1. Trạng thái đề tài (`ProjectStatus`)

```mermaid
stateDiagram-v2
    [*] --> PENDING : Giảng viên đăng ký đề tài
    PENDING --> PENDING : Chủ nhiệm sửa đề tài
    PENDING --> [*] : Chủ nhiệm xóa đề tài
    PENDING --> ONGOING : Admin duyệt\n(+ thông báo, + phê duyệt kinh phí)
    PENDING --> REJECTED : Admin từ chối kèm lý do\n(+ thông báo)
    ONGOING --> ONGOING : Nộp báo cáo tiến độ
    ONGOING --> COMPLETED : Chủ nhiệm nộp hồ sơ nghiệm thu\n(chỉ một lần)
    REJECTED --> [*]
    COMPLETED --> [*]

    note right of PENDING
        Chỉ ở PENDING mới được sửa/xóa
        (ProjectServiceImpl.updateProject/deleteProject)
    end note
    note right of ONGOING
        Báo cáo tiến độ và nghiệm thu
        chỉ chấp nhận khi ONGOING
    end note
```

| Chuyển trạng thái | Ai | Kiểm tra trong mã |
|---|---|---|
| → PENDING | Giảng viên | `ProjectServiceImpl.createProject` gán mặc định |
| PENDING → ONGOING / REJECTED | Admin | `validateAdminStatusTransition`: đích chỉ ONGOING/REJECTED, nguồn phải là PENDING |
| ONGOING → COMPLETED | Chủ nhiệm | `ProjectSubmissionServiceImpl.submitFinalSubmission`: ONGOING, đúng chủ nhiệm, chưa nộp |
| Mọi chuyển trạng thái | — | Sau commit phát `SearchIndexEvent` để chỉ mục Lucene phản ánh trạng thái mới |

## 6.2. Trạng thái bài báo (`PaperStatus`)

```mermaid
stateDiagram-v2
    [*] --> PENDING : Giảng viên khai báo
    PENDING --> PENDING : Tác giả sửa
    PENDING --> [*] : Tác giả xóa
    PENDING --> APPROVED : Admin xác thực
    PENDING --> REJECTED : Admin từ chối kèm lý do
    APPROVED --> REJECTED : Admin xác thực lại
    REJECTED --> APPROVED : Admin xác thực lại
```

> `PaperServiceImpl.verifyPaper` chỉ cấm đích `PENDING`, không ràng buộc trạng thái nguồn, nên admin có thể đổi
> kết quả xác thực. Sửa/xóa chỉ được phép khi `PENDING`.

## 6.3. Trạng thái trích xuất văn bản của tệp đính kèm (`ExtractionStatus`)

```mermaid
stateDiagram-v2
    [*] --> KiemTra : Tệp được tải lên
    state KiemTra <<choice>>
    KiemTra --> REJECTED : quá số trang PDF / ZIP bomb DOCX / tỉ lệ nén bất thường
    KiemTra --> Parse : hợp lệ
    state Parse <<choice>>
    Parse --> TIMEOUT : vượt thời gian cho phép
    Parse --> FAILED : tệp hỏng, có mật khẩu
    Parse --> NO_TEXT : không có lớp văn bản (PDF ảnh)
    Parse --> TRUNCATED : vượt giới hạn ký tự (cắt bớt)
    Parse --> SUCCESS : đầy đủ
    PENDING --> Parse : bản ghi cũ chưa trích xuất\n(trích xuất bù khi dựng chỉ mục)

    REJECTED --> [*] : từ chối tải lên (400), xóa tệp
    TIMEOUT --> [*] : từ chối tải lên (400), xóa tệp
    FAILED --> [*] : từ chối tải lên (400), xóa tệp
    NO_TEXT --> [*] : lưu, không có nội dung tìm kiếm
    TRUNCATED --> [*] : lưu, lập chỉ mục phần đã trích
    SUCCESS --> [*] : lưu, lập chỉ mục
```

> `ExtractionResult.isAcceptable()` quyết định tệp được giữ (SUCCESS, TRUNCATED, NO_TEXT) hay bị từ chối.

## 6.4. Trạng thái tin nhắn sự kiện trong RabbitMQ

```mermaid
stateDiagram-v2
    [*] --> ChoGui : afterCommit → publish()
    ChoGui --> DaXacNhan : broker confirm (≤ 3s)
    ChoGui --> XuLyTrucTiep : lỗi / không xác nhận / circuit breaker đang mở
    DaXacNhan --> TrongHangDoi : lưu bền (durable)
    TrongHangDoi --> DangXuLy : consumer nhận (prefetch 10)
    DangXuLy --> HoanTat : ack
    DangXuLy --> ThuLai : ngoại lệ
    ThuLai --> DangXuLy : sau 1s, 2s (tối đa 3 lần)
    ThuLai --> DLQ : hết số lần thử → reject
    XuLyTrucTiep --> HoanTat
    HoanTat --> [*]
    DLQ --> [*] : chờ điều tra thủ công
```

## 6.5. Sơ đồ hoạt động: vòng đời một đề tài NCKH

```mermaid
flowchart TD
    S((Bắt đầu)) --> A[Giảng viên cập nhật hồ sơ cá nhân]
    A --> B[Đăng ký đề tài: tiêu đề, mục tiêu, sản phẩm, kinh phí dự kiến, thành viên]
    B --> C[Tải lên thuyết minh PDF/DOCX]
    C --> C1{Tệp hợp lệ?}
    C1 -- Không --> C
    C1 -- Có --> D[Trích xuất nội dung, lập chỉ mục]
    D --> E{Admin xét duyệt}
    E -- Từ chối --> R[REJECTED + thông báo lý do] --> X((Kết thúc))
    E -- Duyệt --> F[ONGOING + thông báo]
    F --> G[Admin phê duyệt kinh phí + thông báo]
    G --> H[Nộp báo cáo tiến độ]
    H --> H1{Hoàn thành?}
    H1 -- Chưa --> H
    H1 -- Rồi --> I[Tải lên báo cáo tổng kết PROJECT_FINAL]
    I --> J[Nộp hồ sơ nghiệm thu → COMPLETED]
    J --> K[Admin lập hội đồng: 1 chủ tịch, 1 thư ký, các phản biện]
    K --> L[Phân công đề tài cho hội đồng]
    L --> M[Thành viên hội đồng xem minh chứng, chấm điểm, ghi biên bản]
    M --> N[Thống kê trên dashboard]
    N --> X
```

## 6.6. Sơ đồ hoạt động: xử lý tải lên tệp (có làn trách nhiệm)

```mermaid
flowchart LR
    subgraph GV["Giảng viên"]
        a1[Chọn tệp, loại minh chứng] --> a2[Gửi yêu cầu]
        a9[Nhận kết quả]
    end
    subgraph APP["Backend"]
        b1{Có quyền sửa?} -- Không --> e403[403]
        b1 -- Có --> b2{Đuôi + MIME thật là PDF/DOCX?}
        b2 -- Không --> e400a[400]
        b2 -- Có --> b3[Ghi tệp tên UUID]
        b3 --> b4[Trích xuất có giới hạn]
        b4 --> b5{Chấp nhận được?}
        b5 -- Không --> b6[Xóa tệp] --> e400b[400 + lý do]
        b5 -- Có --> b7[Lưu bản ghi]
        b7 --> b8{Commit thành công?}
        b8 -- Không --> b9[afterRollback: xóa tệp] --> e500[Lỗi]
        b8 -- Có --> b10[afterCommit: phát sự kiện] --> ok[200]
    end
    subgraph MQ["RabbitMQ + Consumer"]
        c1[Nhận sự kiện] --> c2[Đọc đề tài và nội dung tệp] --> c3[Cập nhật chỉ mục Lucene]
    end
    a2 --> b1
    e403 --> a9
    e400a --> a9
    e400b --> a9
    e500 --> a9
    ok --> a9
    b10 -.-> c1
```
