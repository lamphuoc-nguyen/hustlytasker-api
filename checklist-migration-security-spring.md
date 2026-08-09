# Checklist Migration Auth/Security: Vibe-coding (Next.js) → Production SaaS (Spring Boot)

> Nguồn đối chiếu chức năng: `F01-auth__class.svg`, `F01-auth__sequence.svg`, `F01-auth__state.svg`
> Mục tiêu: không chỉ **parity chức năng** với bản cũ, mà đạt **chuẩn production của một SaaS doanh nghiệp** — có khách hàng trả tiền, có nghĩa vụ bảo vệ dữ liệu, có thể bị audit/pentest.
> Nguyên tắc thứ tự: mỗi giai đoạn build xong, test xong, review xong mới sang giai đoạn sau. Giai đoạn A là xương sống — sai ở đây thì mọi giai đoạn sau phải làm lại.

---

## ✅ Giai đoạn 0 — Nền tảng (đã hoàn thành)
- [x] Spring Modulith 8 module
- [x] Package `common` (Exception, ApiResponse)
- [x] Entity `User` + `BaseEntity` (createdAt/updatedAt)
- [x] Flyway `V2__add_updatedAt_to_user.sql`
- [x] JPA Auditing
- [x] User Repository/Service/DTO/Controller
- [x] pom.xml: Spring Security + JJWT
- [x] SecurityConfig cơ bản

---

## 🔲 Giai đoạn A — JWT Core, Session Thật, Login Cơ Bản & Cookie Architecture

> Khác bản trước: thêm entity `Session` (đã có sẵn trong diagram cũ, trước đây bị bỏ sót), mô hình **access token ngắn hạn + refresh token dài hạn**, và **2 bộ endpoint tách biệt cho web (cookie) và mobile/partner API (Bearer token)** — tách endpoint thay vì phân nhánh theo header để dễ test/audit/đọc log hơn.

- [ ] **A1.** Migration mở rộng `User`: `failedLoginAttempts`, `lockedUntil`, `lastLoginAt`, `lastLoginIp`, `sessionVersion`, `authProvider`, `googleId UNIQUE NULL`, `emailVerified`, `password` cho phép NULL
- [ ] **A2.** Entity `Session`: `id`, `userId`, `refreshTokenHash`, `clientType` (`WEB`/`MOBILE`/`API`), `deviceInfo`/`userAgent`, `ipAddress`, `createdAt`, `expiresAt`, `revokedAt nullable` — nền để logout **từng thiết bị**, không chỉ logout toàn bộ qua sessionVersion. `clientType` giúp phân biệt session nào thuộc web/mobile khi audit.
- [ ] **A3.** `JwtUtil.java`:
  - Access token: TTL ngắn (**15 phút**), chứa `userId`, `role`, `sessionVersion`
  - Refresh token: TTL dài (7–30 ngày tùy policy), là random string (không phải JWT) — hash trước khi lưu vào `Session.refreshTokenHash`, chỉ trả raw 1 lần
- [ ] **A4.** `CustomUserDetailsService.java`
- [ ] **A5.** `JwtAuthenticationFilter.java` — đọc access token ưu tiên từ **HttpOnly cookie** (web), fallback đọc từ header `Authorization: Bearer` (mobile/partner API) → verify + đối chiếu `sessionVersion`
- [ ] **A6. Web endpoint — `POST /api/auth/login`:** set 2 HttpOnly cookie riêng (access + refresh), **không** trả token qua response body, tạo `Session(clientType=WEB)`
- [ ] **A6b. Mobile/Partner endpoint — `POST /api/mobile/auth/login`:** trả access + refresh token qua response body (JSON), **không** set cookie, tạo `Session(clientType=MOBILE)`. Tách hẳn controller/route khỏi luồng web — tránh 1 method xử lý 2 hành vi khác nhau tùy header, dễ gây bug và khó test.
- [ ] **A7. Web endpoint — `POST /api/auth/refresh`:** đọc refresh token từ cookie (path giới hạn `/api/auth/refresh`) → verify hash trong `Session`, chưa `revokedAt`, chưa hết hạn → set cookie access token mới **+ rotate refresh token** (revoke token cũ, insert token mới)
- [ ] **A7b. Mobile endpoint — `POST /api/mobile/auth/refresh`:** đọc refresh token từ **request body** (không có cookie ở mobile) → cùng logic verify + rotate như A7, trả token mới qua JSON body
  > ⚠️ Đây là điểm sửa quan trọng so với bản trước: refresh **phải có 2 nguồn đọc token tương ứng 2 loại client**, nếu chỉ đọc từ cookie thì mobile app không có cách nào refresh — luồng mobile coi như gãy dù có khai báo "hỗ trợ song song".
- [ ] **A8.** `POST /api/auth/logout` (web) / `POST /api/mobile/auth/logout` (mobile) — revoke đúng 1 `Session` hiện tại (không đụng session khác); web thêm bước xóa cookie ở response
- [ ] **A9.** `POST /api/auth/logout-all-devices` — revoke toàn bộ `Session` của user (mọi `clientType`) + `sessionVersion += 1` (đây mới là hành vi "logout everywhere" đúng nghĩa, áp dụng chung cho cả web lẫn mobile)
- [ ] **A10. (Security)** `BCryptPasswordEncoder(strength=12)`
- [ ] **A11. (Security)** Cookie flags phân tách rõ (chỉ áp dụng cho web endpoint):
  - **Access token cookie:** `HttpOnly`, `Secure`, `SameSite=Lax`, TTL 15 phút
  - **Refresh token cookie:** `HttpOnly`, `Secure`, `SameSite=Strict`, path giới hạn `/api/auth/refresh`
- [ ] **A12. (Security — bắt buộc, không phải tùy chọn)** CSRF token (double-submit cookie hoặc synchronizer token) cho **mọi** mutating endpoint (POST/PUT/DELETE) ở luồng web dùng cookie. `SameSite=Lax` chặn được phần lớn CSRF nhưng không nên là lớp phòng thủ duy nhất cho SaaS xử lý dữ liệu doanh nghiệp — pentest sẽ bắt lỗi nếu thiếu. Luồng mobile dùng Bearer token thì **không cần CSRF** (không tự động đính kèm nên không có rủi ro CSRF).
- [ ] **A13.** SecurityConfig: CORS whitelist chính xác domain FE (không dùng `*`), session policy `STATELESS`
- [ ] **A14.** JWT secret key **tối thiểu 256-bit**, sinh random, không hardcode (xem Giai đoạn G — Secrets Management)
- [ ] **A15.** Test luồng web: login (kiểm tra đúng 2 cookie, đúng flag `Lax`/`Strict`, đúng path) → refresh qua cookie → logout 1 device → logout-all; verify access token cũ chết ngay sau logout-all
- [ ] **A16.** Test luồng mobile: login trả token qua body → refresh bằng token trong body (không cookie) → logout đúng 1 session, không ảnh hưởng session web khác của cùng user
- [ ] **A17.** Test bảo mật: JWT tampering (đổi `alg` sang `none`, sửa payload không ký lại) → phải reject; CSRF test — request mutating không kèm CSRF token từ origin khác → phải bị chặn

---

## 🔲 Giai đoạn B — Chống Brute-force Login

- [ ] **B1.** Entity `LoginAttempt` (emailTried, ipAddress, success, failReason, startTime)
- [ ] **B2.** Lockout: sai 5 lần → `lockedUntil = now + 15p`; đang khóa → chặn ngay trước khi chạm bcrypt
- [ ] **B3.** Đúng password → reset counter, cập nhật `lastLoginAt`/`lastLoginIp`
- [ ] **B4. (Security)** Message lỗi generic, không tiết lộ email tồn tại hay không, không tiết lộ còn bao nhiêu giây bị khóa
- [ ] **B5. (Security)** Cân nhắc **thời gian phản hồi đồng đều** giữa case "email không tồn tại" và "sai password" (tránh timing attack lộ email tồn tại)
- [ ] **B6.** Test: 5 fail → khóa 15p; timing giữa 2 case lỗi không lệch quá rõ

---

## 🔲 Giai đoạn C — Rate Limiting theo IP

- [ ] **C1.** Hạ tầng: **Spring Data Redis** (bắt buộc cho SaaS multi-instance/auto-scaling — Bucket4j in-memory chỉ chấp nhận được cho môi trường dev/demo, KHÔNG dùng production vì mỗi instance đếm riêng)
- [ ] **C2.** `RateLimitService`: `checkLoginIp` (10/phút), `checkSignupIp/Email`, `checkOtpIp/Email`
- [ ] **C3.** Rate limit chạy **trước** bcrypt/DB để tránh DoS tốn CPU
- [ ] **C4. (Production)** Rate limit ở tầng **API Gateway/WAF** (Cloudflare, AWS WAF, Nginx) như lớp phòng thủ đầu tiên — rate limit trong code chỉ là lớp thứ 2, không phải lớp duy nhất
- [ ] **C5.** Test: spam > ngưỡng → 429; xác nhận rate-limit đồng bộ đúng khi chạy ≥2 instance (test riêng, dễ bị bỏ sót)

---

## 🔲 Giai đoạn D — Quên mật khẩu (OTP Flow 3 bước)

- [ ] **D1.** Entity `PasswordResetOTP` (otpHash SHA-256, attemptCount, expiresAt 10p, consumedAt, invalidatedAt)
- [ ] **D2.** Entity `EmailVerificationToken` (tokenHash unique, purpose, expiresAt, usedAt)
- [ ] **D3.** `OtpLib`: generate/hash/verify
- [ ] **D4.** `EmailLib` qua provider production-grade (SES/SendGrid/Postmark — **không** dùng SMTP Gmail cho production, dễ bị rate-limit/vào spam)
- [ ] **D5.** `POST /forgot-password`: rate-limit → tạo OTP → invalidate OTP cũ (updateMany) → gửi email
- [ ] **D6.** `POST /verify-otp`: đúng → transaction set `consumedAt` + tạo `EmailVerificationToken` (TTL 5p) trả rawToken 1 lần; sai → `attemptCount += 1`, đạt 5 → `invalidatedAt`; query lọc `expiresAt`
- [ ] **D7.** `POST /reset-password`: verify token còn hạn/chưa dùng → transaction: `usedAt`, đổi password bcrypt 12, **`sessionVersion += 1`**, **revoke toàn bộ `Session`** (đồng bộ với Giai đoạn A9) → gửi email thông báo
- [ ] **D8. (Security)** Không log raw OTP/token; response forgot-password giống nhau dù email tồn tại hay không (chống enumeration)
- [ ] **D9.** Test đủ 4 trạng thái OTP + race condition: 2 request verify-otp đồng thời cùng 1 OTP đúng — chỉ 1 request được consume (cần lock hoặc unique constraint, không chỉ dựa vào check-then-set)

---

## 🔲 Giai đoạn E — Signup + Xác thực Email

- [ ] **E1.** Signup: tạo `User` chưa verify, hash password
- [ ] **E2.** `EmailVerificationToken` purpose `EMAIL_VERIFICATION`, TTL 24h, gửi mail
- [ ] **E3.** `GET /verify-email?token=`: set `emailVerified = true`
- [ ] **E4. (Security)** Rate-limit signup theo IP/email
- [ ] **E5. (Quyết định chính sách)** User chưa verify email: cho login giới hạn (đọc-only) hay chặn hẳn? — **cần quyết định rõ ràng bằng văn bản**, đừng để ngầm định như code cũ
- [ ] **E6. (Password Policy — thiếu ở bản trước)** Độ dài tối thiểu 8–12 ký tự, kiểm tra password phổ biến (đối chiếu offline danh sách top leaked password hoặc gọi k-anonymity API của haveibeenpwned), không cho trùng 3-5 password gần nhất (bảng `PasswordHistory` nếu cần)

---

## 🔲 Giai đoạn F — Google OAuth2 Login

- [ ] **F1.** `spring-boot-starter-oauth2-client`, config client-id/secret/redirect-uri
- [ ] **F2.** SecurityConfig hỗ trợ song song local JWT + OAuth2
- [ ] **F3.** Custom `OAuth2UserService`: match `googleId` → match `email` (link) → tạo mới (`authProvider=GOOGLE`, `password=null`)
- [ ] **F4.** Login Google thành công (luồng web) → set HttpOnly cookie access + refresh giống A6, tạo `Session(clientType=WEB)` giống hệt luồng local
- [ ] **F5. (Security)** Validate `state` param chống CSRF; **redirect URI whitelist chính xác** (không dùng wildcard) — đây là lỗi cấu hình OAuth phổ biến nhất dẫn đến account takeover
- [ ] **F6.** Test: user mới qua Google; user cũ link tài khoản đúng, không tạo trùng; thử redirect URI giả mạo → phải bị Google/Spring reject

---

## 🔲 Giai đoạn G — Production Hardening (MỚI, bắt buộc cho SaaS doanh nghiệp)

### G1. Secrets Management
- [ ] Không hardcode bất kỳ secret nào (JWT key, DB password, Google secret, SMTP key) trong `application.yml` commit vào git
- [ ] Dùng biến môi trường tối thiểu; production thật nên dùng Vault/AWS Secrets Manager/GCP Secret Manager
- [ ] Secret rotation policy — ít nhất định nghĩa quy trình xoay JWT secret khi nghi ngờ rò rỉ

### G2. Security Headers & Network
- [ ] Spring Security `headers()`: `Content-Security-Policy`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Strict-Transport-Security` (HSTS)
- [ ] Toàn bộ traffic bắt buộc HTTPS (redirect HTTP→HTTPS ở LB/gateway)
- [ ] Tắt Swagger UI / OpenAPI docs ở profile `production` (chỉ bật `dev`/`staging`)
- [ ] Secure Spring Actuator: chỉ expose `/health`; các endpoint nhạy cảm (`/env`, `/heapdump`, `/beans`) phải auth riêng hoặc tắt hẳn ở production

### G3. Input Validation & Error Handling
- [ ] Bean Validation (`@Valid`, `@Email`, `@Size`) trên **mọi** DTO request
- [ ] Global exception handler (`@ControllerAdvice`) — đảm bảo **không bao giờ** trả stack trace/raw exception message cho client ở production
- [ ] Chuẩn hóa response lỗi (mã lỗi, message an toàn, không rò rỉ chi tiết hệ thống)

### G4. Observability & Audit
- [ ] Structured logging riêng cho sự kiện auth (login success/fail, lock account, password reset, session revoke) — tách log stream để dễ điều tra sự cố
- [ ] Alerting: spike fail-login bất thường, nhiều IP cùng brute-force 1 account (credential stuffing pattern)
- [ ] Correlation/trace ID xuyên suốt request để debug production
- [ ] Metrics cơ bản (login success rate, token refresh rate, OTP fail rate) qua Micrometer/Actuator → Prometheus/Grafana nếu có hạ tầng

### G5. Testing đạt chuẩn senior
- [ ] Unit test từng service (không chỉ happy path — cả exception path)
- [ ] Integration test dùng **Testcontainers** (Postgres, Redis thật) — không mock DB
- [ ] Test riêng cho race condition: verify-otp đồng thời, refresh-token đồng thời
- [ ] Security test: SQL injection cơ bản, JWT tampering (đổi alg=none, sửa payload không ký lại), IDOR (user A gọi API session của user B)
- [ ] Load test cơ bản cho endpoint login/refresh (biết được ngưỡng chịu tải trước khi launch)

### G6. Dependency & Compliance
- [ ] Quét lỗ hổng dependency trong CI (OWASP Dependency-Check / Snyk / GitHub Dependabot)
- [ ] Pin version các thư viện security-critical (JJWT, Spring Security) — không dùng `LATEST`
- [ ] Nếu SaaS phục vụ khách hàng EU/có PII → rà soát nhanh yêu cầu GDPR cơ bản (quyền xóa tài khoản, export dữ liệu) — ghi nhận as backlog nếu chưa làm ngay

### G7. Nice-to-have (theo yêu cầu thực tế, không phải blocker launch)
- [ ] MFA/2FA (TOTP) — cân nhắc nếu SaaS xử lý dữ liệu nhạy cảm
- [ ] CAPTCHA (hCaptcha/Turnstile) cho signup/forgot-password — lớp chống bot bổ sung ngoài rate-limit
- [ ] Device fingerprinting / "new device" email alert khi login từ thiết bị lạ

---

## 📌 Thứ tự ưu tiên tổng thể nếu launch có deadline
1. **A → B → C** là bắt buộc tuyệt đối trước khi có bất kỳ user thật nào (không có thì hệ thống login trần trụi, brute-force được ngay)
2. **G1, G2, G3** (secrets, headers, error handling) phải xong **song song** với A-C, không phải "làm sau" — đây là sai lầm kinh điển của giai đoạn "migrate xong mới hardening"
3. **D, E, F** có thể launch dần theo tính năng (MVP có thể chưa cần Google OAuth ngay)
4. **G4, G5, G6** nên có trước khi lấy khách hàng trả tiền đầu tiên, không nhất thiết trước bản demo nội bộ
5. **G7** làm theo nhu cầu thực tế, không phải điều kiện launch

## 📌 Ghi chú xuyên suốt
- Index đầy đủ trên các cột dùng query (`userId`, `expiresAt`, `tokenHash`, `refreshTokenHash`)
- Không tiết lộ tồn tại của user qua bất kỳ error message nào (login, signup, forgot-password)
- Mọi transaction đổi trạng thái quan trọng (password + sessionVersion, verify OTP + tạo token, session revoke) bắt buộc `@Transactional` và cân nhắc `SELECT ... FOR UPDATE` hoặc unique constraint để tránh race condition
