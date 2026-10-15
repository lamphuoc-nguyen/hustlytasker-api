// Finance — F14 · Finance & invoice. Giai đoạn B (2026-08-30, D1/D2 qua AskUserQuestion): module MỚI sở
// hữu 4 bảng — `Invoice`/`InvoiceItem` dời từ `portal.entity` (viết DUY NHẤT lần đầu tiên, F09 chỉ từng
// đọc), cộng `Payment`/`BillingProfile` map mới hoàn toàn từ baseline DDL sẵn có
// (`V1__baseline.sql:481`/`:986`). `InvoiceStatus` dời theo `Invoice`.
//
// D1 — `finance -> portal::invoice`: `portal` khai NamedInterface hẹp `portal.invoice.InvoicePortalQuery`
// (đọc-only, hình dạng y hệt những gì `PortalInvoiceServiceImpl`/`PortalSnapshotServiceImpl` cần), `finance`
// cung cấp bean implement (`finance.invoice.InvoicePortalQueryAdapter`) — đúng khuôn port/adapter
// `task.rank.MonthlyRankQuery` / `payroll.rank.MonthlyRankQueryAdapter` của F13. KHÔNG có cạnh ngược
// `portal -> finance::*` nào: `portal` chỉ biết interface của chính nó, không import package `finance`.
//
// D3-của-F13 tiếp tục: `finance` là caller THỨ HAI của `portal::audit` (`payroll` là caller đầu tiên) —
// msg#53 `auditLog.create(action finance.payment_recorded) best effort`.
//
// D2 — `client.service.ClientBillingService` (NamedInterface `client::service`, MỞ LẦN ĐẦU TIÊN cho module
// `client` — trước F14 module đó chưa từng có service nào, chỉ entity/repository đọc-only) là cổng DUY NHẤT
// `finance` được phép ghi `Client.depositBalance` — KHÔNG mở `client::entity`/`client::repository` rồi tự
// `save()`, đúng nguyên tắc A1 (F05) "chỉ module sở hữu mới ghi bảng của nó". `finance` vẫn cần
// `client::entity`/`client::repository` cho các lượt ĐỌC (msg#7 gom family, msg#47 `client.findFirst`).
//
// Không entity nào của `finance` giữ `@ManyToOne` sang module khác — khoá thô String/Integer, đúng tiền lệ
// `Task.workspaceId` của F05 R1. `Payment` scalar không FK ở CẢ hai chiều `invoiceId`/`clientId` (đúng baseline
// DDL, không phải sơ suất — xem F14_FINANCE_INVOICE_CHECKLIST.md §0 bảng "schema facts").
//
// Giai đoạn C (2026-09-01): thêm hai NamedInterface mới.
// - `portal::pdf` — `InvoicePdfRenderer` (`portal.pdf`, đúng khuôn `portal.audit`/`portal.invoice`) để
//   `generateInvoicePDF` (msg#31-40) tái dùng `OpenPdfInvoiceRenderer` thay vì dựng OpenPDF layout lần
//   hai. `finance` dựng `InvoicePdfData` từ payload request của chính nó, không đọc `Invoice` nào.
// - `tenant::event` — `WorkspaceHardDeletedEvent`, `FinanceWorkspaceEventListener` đóng đúng lỗ hổng
//   `Invoice_workspaceId_fkey ON DELETE SET NULL` mà checklist §5 nêu (xoá workspace mà không dọn sẽ để
//   lại `Invoice`/`Payment` mồ côi, không `workspaceId`-finder nào với tới) — cùng tiền lệ
//   `PayrollWorkspaceEventListener` (F13) cho `payroll::*`.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "client::entity",
                "client::repository",
                "client::service",
                "task::entity",
                "task::repository",
                "task::util",
                // Payroll period round B (KE-HOACH-KY-LUONG §4.3/§4.6): invoices by period read the workspace's periods
                // through task's port `PayrollPeriodQuery` (payroll implements it) — no edge to `payroll` itself.
                "task::rank",
                // Video review R2 (SPEC.md §3.2): task::scope — invoices, payments, PDF and billing profiles need VIEW_MONEY over the workspace (1615). The API exposes no tenant::access type.
                "task::scope",
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "tenant::event",
                "user::entity",
                "user::repository",
                "portal::audit",
                "portal::invoice",
                "portal::pdf",
                "auth::service",
                // F17 Giai đoạn E (2026-09-09): gate quota/feature/khoá ghi — chiều X -> billing, không vòng.
                "billing::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository"
        }
)
package xyz.hustlytasker.finance;
