// Payroll — F13 · Chốt lương. Chốt 2026-08-30 (D1, qua AskUserQuestion): module MỚI sở hữu các bảng lương — Payroll,
// MonthlyBonus, MonthlyRank (dời từ `task.rank.entity`, đóng OPEN_ITEMS N7), rồi PayrollPeriod, PayrollPeriodItem, BonusTier
// (round A). Round E (quyết định 2026-10-13): V86 xoá hẳn các bảng cũ không còn ai đọc — PayrollLock (V80 đã chép vào
// PayrollPeriod), BonusConfig (V83 đã chép vào BonusTier), ErrorLog / ErrorDictionary (điểm phạt, gỡ ở round A2) — cùng các
// cột điểm phạt / hạng của MonthlyRank và Task.isPenalized.
//
// Cạnh biên dịch `payroll -> task::rank` (xem `task/rank/package-info.java`): `task` khai báo port, `payroll` cung cấp bean
// implement (`payroll.rank.PayrollCycleGateQueryAdapter`, `PayrollPeriodQueryAdapter`). Không có cạnh ngược
// `task -> payroll`, nên không đóng vòng dù `payroll` cần đọc `Task` (msg#16/#17 — doanh thu theo assignee, hai aggregate
// trên `task::repository`). Round A2 (Q6): port đầu tiên `MonthlyRankQuery` (guard Rank D) đã gỡ cùng việc xếp hạng A/B/C/D.
//
// D3 (2026-08-30, Giai đoạn C): `payroll` là module ĐẦU TIÊN ghi thật vào `AuditLog` — bảng này do
// `portal` sở hữu. KHÔNG phụ thuộc `portal::entity`/`portal::repository` (thử ở Giai đoạn B làm
// `ModulithTest` đỏ ngay — `portal` khi đó chưa mở gì cả) — `portal` mở một NamedInterface HẸP mới,
// `portal::audit` (chỉ `AuditLogService`, KHÔNG phải cả package `portal.entity`/`portal.repository`),
// đúng nguyên tắc A1 "chỉ module sở hữu mới ghi bảng của nó" (F05) và đúng hình dạng
// `ClientRequestActionsServiceImpl.accept` gọi `TaskService.createTask` thay vì tự viết `Task` (F10 A1).
//
// D9: bậc thưởng (`BonusConfig` cũ, nay `BonusTier`) đọc theo `profileId` của `Workspace` cha (`Workspace.profileId`
// nullable) — cần `tenant::service` cho `ProfileAccessService.verifyAccess(ADMIN)`, cùng guard workspace-level
// `WorkspaceAccessService.verifyAccess` đã dùng khắp F04/F05/F10. Round E2 (2026-10-14): "Monthly rank" đọc công tắc
// `WorkspaceSettingsService.monthlyRankCountsAdjustments` (V87, cột của `WorkspaceSettings`) qua cùng cạnh `tenant::service`
// — không thêm cạnh mới.
//
// Không entity nào của `payroll` giữ `@ManyToOne` sang module khác — khoá thô String, đúng tiền lệ
// `Task.workspaceId` của F05 R1.
//
// Round A2 (Q3): cạnh `payroll -> analytics::errorlog` (P4 Giai đoạn C/D — hai adapter đọc/xoá `ErrorLog` cho bảng vàng và
// bảng phân tích) đã gỡ cùng port đó.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "task::entity",
                "task::repository",
                "task::rank",
                // Video review R2 (SPEC.md §3.2): task::scope — the monthly xlsx export carries money columns: VIEW_MONEY over the workspace (1615). The API exposes no tenant::access type.
                "task::scope",
                // TaskStatusCatalog.SALARY_COMPLETED/PENDING_PAY (spec v2 §4) — payroll không được tự định
                // nghĩa lại tập status, phải đọc từ nguồn task sở hữu.
                "task::util",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                // WorkspaceHardDeletedEvent — PayrollWorkspaceEventListener, closes the F02 debt (§0/§5):
                // Payroll/MonthlyBonus carry ON DELETE RESTRICT FKs to Workspace.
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
