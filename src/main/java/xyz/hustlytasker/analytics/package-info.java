// Analytics — P4 · Leaderboard/analytics. Module MỚI, chốt 2026-09-05 qua AskUserQuestion, cùng tiền
// lệ F13 mở `payroll` và P8 mở `media`.
//
// P4 sở hữu 5 bảng và là writer DUY NHẤT của cả 5: `UserPresence` (Giai đoạn B), `Event`,
// `ErrorDictionary`, `PerformanceMetric` (D/F), và bảng session phân tích mà `V15` sẽ tạo (G). Bốn
// bảng đầu đã có DDL từ `V1__baseline.sql` — Giai đoạn B KHÔNG tạo bảng mới, chỉ map entity.
//
// ⚠️ MODULE NÀY KHÔNG ĐƯỢC PHỤ THUỘC `payroll`. P4 cần đọc `ErrorLog`/`MonthlyRank` (do `payroll` sở
// hữu từ F13) nhưng phải đi qua PORT do CHÍNH `analytics` khai và `payroll` implement — đúng khuôn
// `MonthlyRankQuery` (F13 D1: `task` khai interface, `payroll` cung cấp bean). Chiều cạnh vì thế là
// `payroll -> analytics::<port>`, không có chiều ngược, nên không đóng vòng. Thêm một import
// `xyz.hustlytasker.payroll.*` vào đây là làm `ModulithTest` đỏ ngay — và đó là ý đồ.
//
// Vì sao KHÔNG map lại `ErrorLog` ở đây dù P4 đọc nó nhiều hơn `payroll`: map cùng một bảng ở module
// thứ hai là công thức cho hai nguồn sự thật (P4 `D2`). `payroll` giữ quyền sở hữu; `analytics` chỉ đọc.
//
// Cạnh `analytics -> user::entity` là bắt buộc chứ không phải tiện tay: `UserPresence` khoá theo
// `userId` và **không có cột tenant nào** (`P4-4`), nên trục tenant duy nhất của bảng này là
// `User.profileId` — mọi câu đọc phải join sang `User`. Xem javadoc `UserPresenceRepository`.
//
// Giai đoạn C (leaderboard) thêm ba cạnh mới:
// - `task::repository` — `TaskRepository.sumValueByAssigneeIdForStatuses` (F13), TÁI DÙNG nguyên vẹn
//   cho cả doanh thu bảng vàng lẫn doanh thu đang chờ, không viết query mới (P4 checklist `C2`).
// - `task::util` — `TaskStatusCatalog.LEADERBOARD_REVENUE_STATUSES`/`SALARY_PENDING`: mọi tập trạng
//   thái phải đọc từ nguồn `task` sở hữu, không string literal rải rác (cùng luật payroll đã theo).
// - `tenant::service` — `WorkspaceAccessService.verifyAccess(MEMBER)` cho GET/POST leaderboard: bảng
//   vàng hiển thị cho MỌI thành viên workspace (kiểm chứng trên hệ cũ — `Leaderboard.tsx` xuất hiện ở
//   cả `dashboard`, `admin` lẫn `EditorMobileHome`), không phải riêng ADMIN như cụm `AnalyticsActions`
//   (D3 `guard ADMIN`) — hai cụm trong CÙNG diagram có hai mức guard khác nhau.
//
// `ErrorLog` (do `payroll` sở hữu) đọc qua PORT `analytics.errorlog` do CHÍNH module này khai — payroll
// implement (`payroll.leaderboard.LeaderboardErrorLogQueryAdapter`), đúng khuôn `MonthlyRankQuery`
// (F13 D1) nhưng CHIỀU NGƯỢC: ở đây `analytics` là bên khai interface, `payroll` là bên phụ thuộc
// (`payroll -> analytics::errorlog`) — không có cạnh `analytics -> payroll`, nên không đóng vòng dù
// cả hai module cùng cần dữ liệu của nhau (payroll cần `task::rank`, analytics cần `ErrorLog`).
//
// Giai đoạn D thêm MỘT cạnh mới và MỘT interface mới trong cùng named interface đã có:
// - `portal::audit` — `AuditLogService`, cổng ghi DUY NHẤT vào `AuditLog` (bảng do `portal` sở hữu).
//   `analytics` là module thứ hai ghi audit thật, sau `payroll` (F13 D3). Hành động duy nhất:
//   `analytics.error_log_removed` (`D6`, xoá cứng một hàng sổ lỗi). KHÔNG mở `portal::entity`/
//   `portal::repository` — nguyên tắc A1 (F05): chỉ module sở hữu mới ghi bảng của nó.
// - `analytics.errorlog.ErrorLogAnalyticsQuery` — port thứ HAI vào `ErrorLog`, và là port đầu tiên
//   của dự án mang một method GHI (`deleteErrorLog`). Biên giới module KHÔNG đổi: vẫn đúng một cạnh
//   `payroll -> analytics::errorlog`, chỉ số interface bên trong named interface đó tăng từ 1 lên 2.
//   Xem javadoc `analytics/errorlog/package-info.java` cho luật "khi nào được thêm interface thứ ba".
//
// ⚠️ `analytics` KHÔNG được thêm cạnh `payroll::*` để đi lối tắt tới `ErrorLog`. Đường duy nhất vẫn là
// khai thêm method trên port và để `payroll` implement — kể cả cho một lệnh xoá.
//
// Giai đoạn E thêm HAI cạnh đọc-only, cả hai chỉ để lấy TÊN hiển thị cho màn "Hồ sơ vi phạm"
// (`getStaffErrorLogsDetail` nhóm dòng lỗi theo task rồi hiện tên task / tên khách / tên dự án):
// - `client::repository` — `ClientRepository.findByIdIn`, cùng cạnh mà `task`/`portal`/`finance`/`crm`
//   đều đã có từ trước.
// - `crm::repository` — `ProjectRepository.findByIdIn`. **NamedInterface đầu tiên `crm` từng mở.**
//
// ⚠️ Vì sao `analytics` phải tự đọc hai bảng đó thay vì để `task` trả sẵn tên: `Task` giữ `clientId`
// và `projectId`, nên "thêm một query ở `TaskRepository` trả luôn tên" là đường đi trông tự nhiên
// nhất — và nó đóng vòng NGAY. `crm` đã phụ thuộc `task::entity`/`task::repository` (F15 `getClients`
// đọc Task theo `clientId`), nên `task -> crm::repository` tạo `task <-> crm`. `task` cũng không có
// cạnh nào sang `crm` để mà mượn. Cạnh `analytics -> crm::repository` là cách duy nhất không tạo vòng,
// và nó một chiều: `crm` không đọc gì của `analytics`.
//
// ⚠️ Port `errorlog` CỐ Ý không trả các tên đó. `payroll` không được đọc `ErrorDictionary` (bảng của
// `analytics`), và một câu JPQL nối tới nó từ `payroll` là cạnh module lách qua chuỗi ký tự mà
// `ModulithTest` không soi được. Luật hình dạng đã ghi ở javadoc `ErrorLogAnalyticsQuery`.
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
                // P4 Giai đoạn E — CHỈ để resolve tên khách hàng/dự án hiển thị trên màn "Hồ sơ vi
                // phạm". Cả hai đọc-only, tập id do server chọn ra từ Task đã lọc workspaceId.
                "client::repository",
                "crm::repository",
                // RateLimitService — trần cho heartbeat/trackEvent (P4 `D6`, SUY RA: diagram không vẽ
                // con số nào, nhưng đây là hai endpoint client gọi 30 giây một lần).
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                // AuditLogService — P4 `D6` ghi `analytics.error_log_removed`. Cổng ghi DUY NHẤT vào
                // AuditLog; `analytics` là module thứ hai dùng nó sau `payroll` (F13 D3).
                "portal::audit",
                // IpUtil — P4 `G3`: địa chỉ IP của phiên phân tích phải do SERVER suy ra từ
                // request, không lấy từ header người gọi tự khai (lỗ `AUDIT HT-002` của hệ cũ).
                "common::util",
                "common::exception",
                "common::dto-response"
        }
)
package xyz.hustlytasker.analytics;
