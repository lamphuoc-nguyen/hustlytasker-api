// CRM — F15 · CRM & share link. Giai đoạn B (2026-09-01, D1 qua AskUserQuestion): module MỚI, sở hữu
// đúng MỘT bảng — `Project` (baseline DDL sẵn có, chưa từng có code Java map trước F15). `CrmActions`/
// `ShareLinkActions` (class diagram) sẽ sống ở đây làm controller/service của module này.
//
// D1 — hai cạnh phụ thuộc mới, cùng chiều (không cạnh nào ngược lại, nên không đóng vòng module nào):
// - `crm -> client::service` (`ClientAdminService`, MỞ LẦN ĐẦU cho `client`) — cổng ghi DUY NHẤT cho
//   `Client.createClient`; `crm` vẫn giữ `client::entity`/`client::repository` đọc-only sẵn có cho
//   `getClients`/`getClientDetail`/`getTrashedClients` (đúng nguyên tắc A1, F05 — `client` sở hữu bảng
//   của nó, `crm` không tự `save()` một `Client`).
// - `crm -> portal::sharelink` (`ClientShareLinkAdminService`, NamedInterface MỚI của `portal`) — `portal`
//   đã sở hữu bảng `ClientShareLink` từ F09 và giữ nguyên vai trò đó; `crm` chỉ phụ thuộc VÀO cổng ghi mới
//   này để tạo/thu hồi/liệt kê link từ phía admin, không mở `portal::entity` (chưa từng tồn tại NamedInterface
//   đó — xem `portal/package-info.java`: 9 bảng của `portal` không expose entity trực tiếp cho module ngoài
//   nào, kể cả `crm`).
//
// `tenant::entity`/`tenant::repository`/`tenant::service` — resolve `Workspace -> profileId`
// (`ProfileAccessService.verifyAccess(ADMIN)` cho `canManageShareLinks`, §0 checklist) cùng khuôn
// `FinanceProfileResolver` của F14. `task::entity`/`task::repository` — `getClients` (msg#8) trả về
// "client+project+task tree", cần đọc Task theo `clientId`. `portal::audit` — `crm` là caller THỨ BA
// (`payroll`/`finance` trước đó), 5 hành động audit khuyến nghị ở §1 "Answerable" của checklist.
//
// Không entity nào của `crm` giữ `@ManyToOne` sang module khác — khoá thô Integer/String, đúng tiền lệ
// `Task.workspaceId` của F05 R1.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                // VX-E01: a brand's image goes through the shared image pipeline.
                "media::service",
                "client::entity",
                "client::repository",
                "client::service",
                "portal::sharelink",
                "portal::audit",
                "task::entity",
                "task::repository",
                // VX-E03: the example project's tasks and folders are written by task's own SampleTaskService.
                "task::service",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
                "common::util"
        }
)
package xyz.hustlytasker.crm;
