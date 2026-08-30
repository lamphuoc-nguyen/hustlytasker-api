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
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "task::entity",
                "task::repository",
                "task::rank",
                // TaskStatusCatalog.SALARY_COMPLETED/SALARY_PENDING (D2) — payroll không được tự định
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
                "portal::audit",
                "auth::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository"
        }
)
package xyz.hustlytasker.payroll;
