# Bộ sơ đồ UML – Hệ thống quản lý hồ sơ khoa học (backend)

Các sơ đồ viết bằng [Mermaid](https://mermaid.js.org/), hiển thị trực tiếp trên GitHub/GitLab và VS Code
(tiện ích *Markdown Preview Mermaid Support*), hoặc dán vào https://mermaid.live để xuất PNG/SVG cho thuyết minh.
Mọi tên lớp, bảng, trạng thái, endpoint và hàng đợi đều được đối chiếu với mã nguồn hiện tại.

| # | Tệp | Loại sơ đồ UML | Nội dung |
|---|---|---|---|
| 1 | [01-use-case.md](01-use-case.md) | Use Case + đặc tả | Tác nhân, 23 ca sử dụng, đặc tả UC tải minh chứng, duyệt đề tài, tìm kiếm |
| 2 | [02-kien-truc.md](02-kien-truc.md) | Kiến trúc, Package, Component, Deployment | Kiến trúc phân tầng + hướng sự kiện, phụ thuộc gói, topology RabbitMQ, triển khai Docker Compose |
| 3 | [03-du-lieu.md](03-du-lieu.md) | ERD, Class (miền) | 14 bảng và ràng buộc, lớp thực thể JPA, lược đồ tài liệu Lucene |
| 4 | [04-thiet-ke-chi-tiet.md](04-thiet-ke-chi-tiet.md) | Class (chi tiết) | Thành phần minh chứng/Tika, tìm kiếm/Lucene, messaging/RabbitMQ + thông báo, bảo mật; các mẫu thiết kế |
| 5 | [05-tuan-tu.md](05-tuan-tu.md) | Sequence | Đăng nhập JWT; tải tệp → Tika → MySQL → RabbitMQ → Lucene; tìm kiếm có tự phục hồi; duyệt đề tài → thông báo; nghiệm thu |
| 6 | [06-trang-thai-hoat-dong.md](06-trang-thai-hoat-dong.md) | State, Activity | Trạng thái đề tài, bài báo, trích xuất tệp, tin nhắn RabbitMQ; hoạt động vòng đời đề tài và xử lý tải tệp |

## Xuất ảnh (tùy chọn)

```bash
# cần Node.js; lệnh tải mermaid-cli tạm thời
cd docs/uml
for f in 0*.md; do npx -y @mermaid-js/mermaid-cli -i "$f" -o "images/${f%.md}.svg"; done
```

Mỗi khối `mermaid` trong một tệp được xuất thành một ảnh riêng: `images/<tệp>-<số thứ tự>.svg`.
