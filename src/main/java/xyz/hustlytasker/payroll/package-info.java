// Payroll — F13 · Chốt lương. Chốt 2026-08-30 (D1, qua AskUserQuestion): module MỚI sở hữu toàn bộ 6
// bảng và là writer DUY NHẤT của cả 6 — Payroll, MonthlyBonus, PayrollLock, BonusConfig, ErrorLog
// (đọc-only, xem javadoc entity), và MonthlyRank dời từ `task.rank.entity` (TODO(F13) cũ, đóng
// OPEN_ITEMS N7). Cả 6 bảng đã có DDL baseline từ trước (V1__baseline.sql), Giai đoạn B không tạo
// bảng mới, chỉ map entity/repository.
//
// Cạnh biên dịch `payroll -> task::rank` LÀ CẠNH DUY NHẤT của port/adapter đầu tiên trong dự án (xem
// `task/rank/package-info.java` + `MonthlyRankQuery`): `task` khai báo interface, `payroll` cung cấp
// bean implement (`payroll.rank.MonthlyRankQueryAdapter`). Không có cạnh ngược `task -> payroll`, nên
// không đóng vòng dù `payroll` cần đọc `Task` (msg#16/#17 — doanh thu theo assignee, hai aggregate mới
// trên `task::repository`) và `task` cần đọc rank mới nhất (hai guard Rank D ở
// `TaskServiceImpl.assignTask` / `TaskMarketplaceServiceImpl.claim`).
//
// D3 (2026-08-30, Giai đoạn C): `payroll` là module ĐẦU TIÊN ghi thật vào `AuditLog` — bảng này do
// `portal` sở hữu. KHÔNG phụ thuộc `portal::entity`/`portal::repository` (thử ở Giai đoạn B làm
// `ModulithTest` đỏ ngay — `portal` khi đó chưa mở gì cả) — `portal` mở một NamedInterface HẸP mới,
// `portal::audit` (chỉ `AuditLogService`, KHÔNG phải cả package `portal.entity`/`portal.repository`),
// đúng nguyên tắc A1 "chỉ module sở hữu mới ghi bảng của nó" (F05) và đúng hình dạng
// `ClientRequestActionsServiceImpl.accept` gọi `TaskService.createTask` thay vì tự viết `Task` (F10 A1).
//
// D9: `BonusConfig` đọc theo `profileId` của `Workspace` cha (`Workspace.profileId` nullable) — cần
// `tenant::service` cho `ProfileAccessService.verifyAccess(ADMIN)`, cùng guard workspace-level
// `WorkspaceAccessService.verifyAccess` đã dùng khắp F04/F05/F10.
//
// Không entity nào của `payroll` giữ `@ManyToOne` sang module khác — khoá thô String, đúng tiền lệ
// `Task.workspaceId` của F05 R1.
//
// P4 Giai đoạn C thêm cạnh `payroll -> analytics::errorlog`: `analytics` (bảng vàng leaderboard) cần
// đọc `ErrorLog` — bảng `payroll` sở hữu — CHỈ để mở rộng tập userId (`C2b`), không để tính điểm. Thay
// vì `analytics` map lại `ErrorLog` (hai nguồn sự thật) hoặc phụ thuộc thẳng `payroll::entity`
// (`analytics` package-info đã cấm), `analytics` khai interface `LeaderboardErrorLogQuery` và
// `payroll` cung cấp bean implement (`payroll.leaderboard.LeaderboardErrorLogQueryAdapter`) — CHIỀU
// NGƯỢC của `task::rank`/`MonthlyRankQuery` (ở đó `payroll` là bên phụ thuộc; ở đây `payroll` là bên
// implement). Không có cạnh `analytics -> payroll`, nên không đóng vòng.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "task::entity",
                "task::repository",
                "task::rank",
                // TaskStatusCatalog.SALARY_COMPLETED/PENDING_PAY (spec v2 §4) — payroll không được tự định
                // nghĩa lại tập status, phải đọc từ nguồn task sở hữu.
                "task::util",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                // WorkspaceHardDeletedEvent — PayrollWorkspaceEventListener, closes the F02 debt (§0/§5):
                // Payroll/MonthlyBonus/PayrollLock carry ON DELETE RESTRICT FKs to Workspace.
                "tenant::event",
                "user::entity",
                "user::repository",
                // BG5 (2026-09-15) — xuất XLSX backup task theo tháng cần "Client Path" (cha --> con) và tên Project,
                // đúng 15 cột hệ cũ. `client` không phụ thuộc ai, `crm` không phụ thuộc `payroll` ⇒ không vòng.
                "client::entity",
                "client::repository",
                "crm::entity",
                "crm::repository",
                "portal::audit",
                // P4 Giai đoạn C — LeaderboardErrorLogQueryAdapter implements the analytics-declared port.
                "analytics::errorlog",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                "common::entity",
                "common::exception",
                // V65 — payout currencies: a member's pay shown and recorded in their own currency at the live rate.
                "common::fx",
                "common::dto-response",
                "common::repository"
        }
)
package xyz.hustlytasker.payroll;
