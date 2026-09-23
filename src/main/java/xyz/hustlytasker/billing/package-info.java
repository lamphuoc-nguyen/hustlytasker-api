// Billing — F17 · Subscription & payment. Giai đoạn B (2026-09-09): module MỚI, thứ 18 của dự án. Đây là
// tiền NGƯỜI DÙNG trả cho TA (thuê bao SaaS) — ngược chiều hoàn toàn với `finance` (tiền khách của người
// dùng trả cho họ). Hai dòng tiền, hai module, không dùng chung bảng (F17 §0 "đừng mở rộng finance.Payment").
//
// MODULE NÀY SỞ HỮU 7 BẢNG, tất cả tạo ở V17__billing_subscription.sql (không bảng nào có trong baseline):
//   Plan, PlanSubscription, PlanSubscriptionMember, SubscriptionEvent, GatewayTransaction,
//   PlanRedemptionCode, PlanCodeRedemption
//   + PlanTrialGrant (V24, AF A1.7 2026-09-13 — "user này đã dùng thử", khoá chính userId, không FK sang Profile)
// Thêm bảng mới thì thêm vào danh sách này TRONG CÙNG LƯỢT (bài học F08-11: ModulithTest kiểm
// allowedDependencies, không kiểm comment — danh sách này là thứ người ta tra để biết bảng thuộc về ai).
//
// Trục tenant là `profileId`, KHÔNG phải `workspaceId` (D2). Mọi entity của module implement
// `ProfileScopedEntity` (D13) để trục profile của WorkspaceScopedRepositoryTest che ngay từ đầu.
// Không entity nào giữ @ManyToOne sang module khác — khoá thô String, đúng tiền lệ Task.workspaceId (F05 R1).
//
// Danh sách phụ thuộc khai ĐẦY ĐỦ NGAY TỪ ĐẦU cho cả B/C/D/E (bài học F12: một danh sách thiếu không phải
// "bước đầu nhỏ hơn", nó là ModulithTest đỏ ở giai đoạn sau):
// - `webhook::*`        — sổ cái webhook dùng chung (F17 D5 dời khỏi `review`); provider `paddle`.
// - `tenant::*`         — `Profile` (điểm gắn thuê bao), `ProfileAccessService.verifyAccess(OWNER)` cho mọi
//                         endpoint thanh toán (D2 mục 1: OWNER, không phải ADMIN; CLIENT tuyệt đối không lọt).
// - `user::*`           — đếm ghế = `User` duy nhất trên mọi profile trong pool, trừ role CLIENT (§2.4-A.5).
// - `portal::audit`     — caller THỨ TƯ của `AuditLogService` (payroll/finance/crm trước đó): mọi chuyển gói,
//                         nhập code, cấp override ghi `workspaceId = null`, `targetType = "Profile"` (D2 mục 4).
// - `notification::*`   — thông báo D9 (sắp hết thử, thu tiền hỏng), thoát giờ im lặng + digest.
// - `auth::service`     — `RateLimitService` cho checkout/webhook/nhập code.
// - `auth::security`    — `CustomUserDetails` ở controller, cùng khuôn mọi controller khác.
// - `user::service`     — AF E1 (2026-09-14): `SystemAdminGuard` dùng chung cho mọi endpoint /api/v1/admin/** (thay bản private
//                         `requireSystemAdmin` từng nằm trong BillingAdminServiceImpl).
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "webhook::entity",
                "webhook::repository",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "user::entity",
                "user::repository",
                "user::service",
                // E: `portal::audit` BỎ — thay bằng port `billing::audit` do portal implement; OC D11 (2026-09-22) gộp port đó
                // vào `common::audit` (dòng cuối danh sách), `billing/audit` xoá.
                "tenant::quota",
                "notification::entity",
                "notification::repository",
                "notification::service",
                "auth::service",
                "auth::security",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                "common::util",
                "common::audit",
                // OC E1 (Q-OC-17 = a): ScheduledJobLock cho BillingJanitor.hourly.
                "common::scheduling"
        }
)
package xyz.hustlytasker.billing;
