# 1. Sơ đồ ca sử dụng (Use Case)

## 1.1. Tác nhân

| Tác nhân | Mô tả | Vai trò hệ thống (`roles.role_name`) |
|---|---|---|
| Khách | Người chưa đăng nhập | — |
| Giảng viên | Chủ nhiệm hoặc thành viên đề tài, tác giả bài báo | `LECTURER` |
| Thành viên hội đồng | Giảng viên được phân công vào hội đồng đánh giá | `LECTURER` + bản ghi `council_members` |
| Quản trị viên | Phòng Khoa học Công nghệ | `ADMIN` |
| RabbitMQ / hệ thống | Tác nhân phụ: xử lý sự kiện bất đồng bộ | — |

> Thành viên hội đồng **không phải** một vai trò riêng: quyền được xác định theo dữ liệu (`council_members`),
> nên một giảng viên vừa có thể là chủ nhiệm đề tài này vừa chấm đề tài khác.

## 1.2. Sơ đồ ca sử dụng tổng quát

```mermaid
flowchart LR
    Guest(["👤 Khách"])
    Lecturer(["👤 Giảng viên"])
    Council(["👤 Thành viên hội đồng"])
    Admin(["👤 Quản trị viên"])
    MQ(["⚙️ RabbitMQ"])

    subgraph SYS["Hệ thống quản lý hồ sơ khoa học"]
        direction TB
        subgraph AUTH["Tài khoản"]
            UC1(["Đăng ký"])
            UC2(["Đăng nhập (JWT)"])
            UC3(["Cập nhật hồ sơ giảng viên"])
        end
        subgraph PRJ["Đề tài NCKH"]
            UC4(["Đăng ký đề tài"])
            UC5(["Sửa / xóa đề tài PENDING"])
            UC6(["Nộp báo cáo tiến độ"])
            UC7(["Nộp kết quả nghiệm thu"])
            UC8(["Tải lên / xem / xóa minh chứng PDF, DOCX"])
            UC9(["Xem nội dung trích xuất (Tika)"])
        end
        subgraph PAP["Bài báo khoa học"]
            UC10(["Khai báo bài báo"])
            UC11(["Duyệt / từ chối bài báo"])
        end
        subgraph ADM["Quản trị"]
            UC12(["Duyệt / từ chối đề tài"])
            UC13(["Phê duyệt kinh phí"])
            UC14(["Tìm kiếm toàn văn đề tài (Lucene)"])
            UC15(["Dựng lại chỉ mục tìm kiếm"])
            UC16(["Quản lý tài khoản, phân quyền"])
            UC17(["Lập hội đồng, phân công đề tài"])
        end
        subgraph EVA["Đánh giá"]
            UC18(["Xem đề tài được phân công"])
            UC19(["Chấm điểm, ghi biên bản"])
        end
        subgraph NTF["Thông báo"]
            UC20(["Xem / đánh dấu đã đọc thông báo"])
            UC21(["Cập nhật chỉ mục bất đồng bộ"])
            UC22(["Gửi thông báo cho chủ nhiệm"])
        end
        subgraph DSH["Thống kê"]
            UC23(["Xem dashboard"])
        end
    end

    Guest --> UC1 & UC2
    Lecturer --> UC3 & UC4 & UC5 & UC6 & UC7 & UC8 & UC9 & UC10 & UC20 & UC23
    Council --> UC18 & UC19 & UC9
    Admin --> UC11 & UC12 & UC13 & UC14 & UC15 & UC16 & UC17 & UC23 & UC8
    UC12 -. "«include»" .-> UC22
    UC13 -. "«include»" .-> UC22
    UC8 -. "«include»" .-> UC21
    MQ --- UC21 & UC22
```

## 1.3. Đặc tả một số ca sử dụng chính

### UC8 – Tải lên minh chứng

| Mục | Nội dung |
|---|---|
| Tác nhân | Giảng viên (chủ nhiệm/thành viên đề tài, tác giả bài báo), Quản trị viên |
| Tiền điều kiện | Đã đăng nhập; có quyền sửa trên đề tài/bài báo đích |
| Luồng chính | 1. Chọn tệp PDF/DOCX, loại minh chứng → 2. Hệ thống kiểm tra quyền, đuôi tệp và MIME thật (Tika) → 3. Lưu tệp → 4. Trích xuất văn bản có giới hạn tài nguyên → 5. Lưu bản ghi + nội dung → 6. Sau commit: phát sự kiện cập nhật chỉ mục |
| Luồng thay thế | 2a. Không có quyền → 403. 2b. Tệp giả mạo đuôi → 400. 4a. Tệp hỏng / ZIP bomb / quá số trang / quá thời gian → 400, xóa tệp đã ghi. 5a. Lỗi CSDL → rollback, xóa tệp đã ghi |
| Hậu điều kiện | Tệp, bản ghi và chỉ mục nhất quán; nội dung tìm kiếm được |

### UC12 – Duyệt / từ chối đề tài

| Mục | Nội dung |
|---|---|
| Tác nhân | Quản trị viên |
| Tiền điều kiện | Đề tài ở trạng thái `PENDING` |
| Luồng chính | 1. Chọn đề tài → 2. Chọn `ONGOING` (duyệt) hoặc `REJECTED` (kèm lý do) → 3. Lưu trạng thái → 4. Sau commit: phát sự kiện cập nhật chỉ mục và thông báo cho chủ nhiệm |
| Luồng thay thế | 2a. Đề tài không ở `PENDING` hoặc trạng thái đích không hợp lệ → 400 |
| Hậu điều kiện | Chủ nhiệm nhận thông báo (UC22) |

### UC14 – Tìm kiếm toàn văn

| Mục | Nội dung |
|---|---|
| Tác nhân | Quản trị viên |
| Luồng chính | 1. Nhập từ khóa (có/không dấu), bộ lọc kinh phí, trạng thái, khoa → 2. Lucene tìm trên tiêu đề, mục tiêu, sản phẩm và **nội dung tệp đính kèm** (chuẩn hóa tiếng Việt, tìm mờ) → 3. Trả danh sách đề tài |
| Luồng thay thế | 2a. Chỉ mục mất/hỏng → tự dựng lại từ MySQL rồi tìm lại. 2b. Không dựng lại được → tìm bằng MySQL (không gồm nội dung tệp) |
