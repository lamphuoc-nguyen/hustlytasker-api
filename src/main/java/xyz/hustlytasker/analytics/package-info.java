// Analytics — P4 · Leaderboard/analytics. Module MỚI, chốt 2026-09-05 qua AskUserQuestion, cùng tiền
// lệ F13 mở `payroll` và P8 mở `media`.
//
// P4 sở hữu các bảng `UserPresence` (Giai đoạn B), `Event`, `PerformanceMetric` (D/F) và bảng session phân tích
// `AnalyticsSession` (V15, G). Các bảng đầu đã có DDL từ `V1__baseline.sql` — Giai đoạn B KHÔNG tạo bảng mới, chỉ map entity.
//
// ⚠️ MODULE NÀY KHÔNG ĐƯỢC PHỤ THUỘC `payroll`. Thêm một import `xyz.hustlytasker.payroll.*` vào đây là làm `ModulithTest`
// đỏ ngay — và đó là ý đồ. Nếu `analytics` cần dữ liệu `payroll` sở hữu, nó khai một PORT để `payroll` implement (chiều
// `payroll -> analytics::<port>`), không bao giờ cạnh `analytics -> payroll`.
//
// Round A2 (owner Q3, 2026-10-12): điểm phạt / sổ ghi lỗi đã gỡ khỏi hệ thống. Port `analytics.errorlog`
// (`LeaderboardErrorLogQuery`, `ErrorLogAnalyticsQuery`), entity/repository `ErrorDictionary`, ba đường error-details /
// error-logs / DELETE error-log và mọi trường `totalPenalty` không còn. Round E (quyết định 2026-10-13): V86 xoá hẳn hai
// bảng `ErrorLog` và `ErrorDictionary`. Ba cạnh chỉ phục vụ các đường đó cũng đã gỡ: `client::repository` /
// `crm::repository` (tên khách/dự án của màn "Hồ sơ vi phạm") và `portal::audit` (audit `analytics.error_log_removed`).
//
// Cạnh `analytics -> user::entity` là bắt buộc chứ không phải tiện tay: `UserPresence` khoá theo
// `userId` và **không có cột tenant nào** (`P4-4`), nên trục tenant duy nhất của bảng này là
// `User.profileId` — mọi câu đọc phải join sang `User`. Xem javadoc `UserPresenceRepository`.
//
// Giai đoạn C (leaderboard) thêm ba cạnh:
// - `task::repository` — `TaskRepository.sumValueByAssigneeIdForStatuses` (F13), TÁI DÙNG nguyên vẹn
//   cho cả doanh thu bảng vàng lẫn doanh thu đang chờ, không viết query mới (P4 checklist `C2`).
// - `task::util` — `TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES`/`PENDING_PAY`: mọi tập trạng
//   thái phải đọc từ nguồn `task` sở hữu, không string literal rải rác (cùng luật payroll đã theo).
// - `tenant::service` — `WorkspaceAccessService.verifyAccess(MEMBER)` cho GET/POST leaderboard: bảng
//   vàng hiển thị cho MỌI thành viên workspace, không phải riêng ADMIN như cụm `AnalyticsActions`
//   (D3 `guard ADMIN`) — hai cụm trong CÙNG diagram có hai mức guard khác nhau.
//
// Giai đoạn G tạo bảng MỚI DUY NHẤT của cả P4 (`V15__analytics_session_split.sql`):
// `AnalyticsSession`. Không cạnh module mới nào ngoài `common::util` — việc tách bảng là chuyện của
// schema, không phải của biên giới module. Nhưng nó SỬA một quan hệ liên module có thật: FK
// `Event.sessionId` thôi trỏ vào `"Session"` (bảng của `auth`) và trỏ sang bảng của `analytics`,
// nên `auth` không còn khả năng xoá dữ liệu của `analytics` bằng một lệnh DELETE vô tình. Xem phần
// đầu của V15 cho toàn bộ lý lẽ.
//
// Giai đoạn F thêm `Event` — bảng đã có DDL từ `V1__baseline.sql`, `analytics` là writer duy nhất.
// Không cạnh module mới.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "user::entity",
                "user::repository",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "task::repository",
                "task::util",
                // Payroll period round B (plan §4.6, 2026-10-13): analytics / leaderboard by period read the periods through the
                // `task.rank` port (`PayrollPeriodQuery.reportScope`) — the read-only window `task` already exposes on payroll's
                // data, so `analytics -> payroll` stays forbidden (payroll implements the port).
                "task::rank",
                // Video review R2 (SPEC.md §3.2): task::scope — Workload / leaderboard / performance resolve the caller's view scope and money there. The API exposes no tenant::access type.
                "task::scope",
                // RateLimitService — trần cho heartbeat/trackEvent (P4 `D6`, SUY RA: diagram không vẽ
                // con số nào, nhưng đây là hai endpoint client gọi 30 giây một lần).
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                // IpUtil — P4 `G3`: địa chỉ IP của phiên phân tích phải do SERVER suy ra từ
                // request, không lấy từ header người gọi tự khai (lỗ `AUDIT HT-002` của hệ cũ).
                "common::util",
                "common::exception",
                "common::dto-response"
        }
)
package xyz.hustlytasker.analytics;
