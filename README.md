# quan-ly-ho-so-khoa-hoc
Hệ thống quản lý hồ sơ khoa học - Đồ án nhóm

# Quan ly ho so khoa hoc backend

Spring Boot 3.2 · Java 17 · MySQL 8 · Redis · RabbitMQ · Apache Lucene 9 · Apache Tika 2.9.

- Sơ đồ UML (use case, kiến trúc, ERD, lớp, tuần tự, trạng thái): [docs/uml/](docs/uml/README.md)
- Báo cáo đánh giá hiệu quả, bảo mật, tốc độ truy xuất: [docs/danh-gia/](docs/danh-gia/bao-cao-danh-gia.md)

## Chay project

### Cach 1: Docker Compose (MySQL + Redis + RabbitMQ + backend)

```bash
export JWT_SECRET=$(openssl rand -base64 32)   # khoa ky JWT, bat buoc giu bi mat
docker compose up -d --build
```

- Backend: http://localhost:8082
- RabbitMQ quan tri: http://localhost:15672 (guest/guest)

### Cach 2: Chay tren may

1. Tao database MySQL ten `quan_ly_ho_so`, import `src/main/resources/database/quanlihoso-with-council-attachment.sql`.
2. Dat bien moi truong (hoac sua `application.properties`):

| Bien | Y nghia | Mac dinh |
|---|---|---|
| `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD` | Tai khoan MySQL | xem `application.properties` |
| `JWT_SECRET` | Khoa ky JWT (Base64, >= 32 byte) | trong -> sinh khoa ngau nhien moi lan khoi dong |
| `RABBITMQ_ENABLED` | Bat xu ly bat dong bo qua RabbitMQ | `false` (xu ly truc tiep, khong can RabbitMQ) |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | Ket noi RabbitMQ | `localhost`, `5672`, `guest`, `guest` |

3. Chay: `./mvnw spring-boot:run` (Windows: `mvnw.cmd spring-boot:run`).

## Kiem thu

Can Docker Desktop dang chay (integration test dung Testcontainers: MySQL, RabbitMQ that).

```bash
# Toan bo unit test + integration test
./mvnw test -Dtest='!QuanLyHoSoBackendApplicationTests' -Dsurefire.failIfNoSpecifiedTests=false

# Rieng tung nhom
./mvnw test -Dtest='RabbitMqMessagingIT'            # RabbitMQ: bat dong bo, DLQ, broker su co
./mvnw test -Dtest='SecurityEvaluationIT'           # danh gia bao mat (OWASP)
./mvnw test -Dtest='SearchPerformanceEvaluationIT'  # do hieu nang -> target/evaluation/search-performance.md
```

## API chinh

- POST `/api/auth/login`, `/api/auth/register`: Dang nhap (JWT), dang ky.
- `/api/projects`: De tai cua giang vien, bao cao tien do, nghiem thu.
- GET `/api/admin/projects?keyword=...`: Tim kiem toan van (Lucene, ca noi dung tep dinh kem).
- PATCH `/api/admin/projects/{id}/status`, `/api/admin/projects/{id}/budget`: Duyet de tai, phe duyet kinh phi.
- `/api/papers`: Bai bao khoa hoc.
- POST `/api/councils`: Tao hoi dong.
- GET `/api/councils`: Lay danh sach hoi dong.
- GET `/api/councils/{id}/members`: Lay thanh vien hoi dong.
- POST `/api/councils/{councilId}/assignments`: Gan de tai/project cho hoi dong.
- POST `/api/councils/evaluations`: Cham diem va nhan xet.
- POST `/api/attachments/upload`: Upload file PDF/DOCX (trich xuat noi dung bang Tika).
- GET `/api/attachments/{attachmentId}`: Xem file tren browser.
- GET `/api/attachments/{attachmentId}/download`: Tai file.
- GET `/api/notifications/me`, `/api/notifications/me/unread-count`, PATCH `/api/notifications/{id}/read`: Thong bao.
