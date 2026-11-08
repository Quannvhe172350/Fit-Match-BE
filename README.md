# FitMatch Backend

Marketplace kết nối Khách hàng – Phòng gym – PT. Spring Boot 3.3.5 · Java 21 · MariaDB · Flyway · JWT · VietQR + Casso webhook · GCS/local storage.

## Chạy nhanh nhất (Docker Compose — cả DB + BE + FE)

```bash
# tại thư mục cha (chứa cả Fit-Match-BE và Fit-Match-FE)
docker compose up -d --build
# FE: http://localhost:3000 — BE: http://localhost:8080 — Swagger: http://localhost:8080/swagger-ui.html
```

## Chạy thủ công (dev)

Yêu cầu: JDK 21+, MariaDB đang chạy ở `localhost:3306`.

```bash
# Cách 1: profile local (khuyến nghị) — cần src/main/resources/application-local.yml
#         (git-ignored; xin file mẫu từ team hoặc tự tạo dựa trên .env.example)
./mvnw spring-boot:run -Dspring-boot.run.profiles=local

# Cách 2: profile mặc định — bắt buộc export JWT_SECRET (fail-fast nếu thiếu)
export JWT_SECRET=$(openssl rand -base64 48)
./mvnw spring-boot:run
```

- Port: **8080** (mọi profile). Flyway tự migrate `V1 → V46` khi khởi động (`ddl-auto: validate` — schema do Flyway quản lý, **không sửa bảng tay**, muốn đổi schema thì thêm `V47__*.sql`).
- Profile `local` tự seed 5 tài khoản: `admin|moderator|finance|operator|customer@fitmatch.local` — mật khẩu chung `Password123!`.
- Không cấu hình `MAIL_HOST` → email chỉ được log ra console (LoggingEmailService).
- `GCS_ENABLED=false` → file upload lưu local `./uploads`.

## Biến môi trường

Xem đầy đủ trong [.env.example](.env.example). Bắt buộc ở prod: `DB_PASSWORD`, `JWT_SECRET`, `CORS_ALLOWED_ORIGINS`, `CASSO_WEBHOOK_SECRET`, `VIETQR_ACCOUNT_NO/NAME` (không có Casso secret thì **mọi webhook thanh toán bị từ chối**).

## Test

### Giới hạn giá vé và PT

- Admin vào **Dữ liệu hệ thống → Tham số hệ thống** để chỉnh **Giá vé/gói tập tối đa** và **Phụ phí PT tối đa mỗi ngày** (VND, áp dụng chung mọi gym).
- Migration `V99` thêm hai cấu hình `gym.pricing.max-ticket-price` và `gym.pricing.max-pt-surcharge-per-day`. Mặc định là `9999999999` VND; admin đặt lại mức trần nghiệp vụ sau khi cập nhật.
- Backend kiểm tra giá khi gym tạo, sửa hoặc đăng bán lại loại vé. Giá vé là giá cả gói; phụ phí PT tính mỗi ngày, không phải tổng phụ phí của gói.
- Hạ trần không tự đổi giá catalog đã lưu hay giá đã chốt trên vé đã bán. Loại vé có giá vượt trần phải sửa giá trước khi lưu hoặc đăng bán lại.
- `GET /api/gym/pricing-limits` cho gym đọc hai giới hạn hiện tại; quyền sửa vẫn chỉ dành cho `ADMIN` qua API cấu hình hệ thống.

### Chạy kiểm thử

```bash
./mvnw test                          # unit tests (mock-based)
# Integration test migration (cần MariaDB thật):
IT_DB_URL=jdbc:mariadb://localhost:3306 IT_DB_USERNAME=root IT_DB_PASSWORD=root123 ./mvnw test -Dtest=FlywayMigrationTest
```

## Deploy

CI/CD qua GitHub Actions (`.github/workflows/cd.yml`): push lên `develop` → build image → GHCR → deploy GCE VM. Toàn bộ secret cấu hình trong GitHub Secrets của repo (xem danh sách trong workflow). Tài khoản bootstrap prod `super_admin` — **đổi mật khẩu ngay sau lần đăng nhập đầu** (`PUT /api/auth/change-password`).

## Kiến trúc

`controller → service (interface/impl/support) → repository → entity`; DTO validation bằng jakarta + `@StrongPassword`; state machine booking tập trung (`BookingLifecycle`); ví escrow 4 bucket (`held/pending/available/frozen`) với pessimistic lock + `@Version`; 3 scheduler idempotent (expire payment order 5', release settlement 15', auto no-show 15'); audit log 46 action; thông báo in-app + email phát sau commit (`@TransactionalEventListener`).

Báo cáo rà soát toàn diện: `../BAO-CAO-RA-SOAT-DU-AN.md`.
