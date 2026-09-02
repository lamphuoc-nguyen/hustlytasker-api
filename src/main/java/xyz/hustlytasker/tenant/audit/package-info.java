// F16 D7 (2026-09-02) — mở NamedInterface này CÓ CHỦ ĐÍCH, và nó đi NGƯỢC chiều với `portal::audit`
// mà `payroll`/`finance`/`crm` dùng. Lý do đầy đủ nằm trong javadoc của `TenantAuditPort`, tóm tắt:
// `portal` đã phụ thuộc `tenant::entity`/`tenant::repository`/`tenant::service`, nên cạnh
// `tenant -> portal::audit` sẽ ĐÓNG VÒNG và ModulithTest đỏ ngay. Nên `tenant` khai port, `portal`
// (chủ sở hữu bảng `AuditLog`) implement — cạnh biên dịch duy nhất là `portal -> tenant::audit`,
// cùng chiều với cạnh đã có.
//
// KHÔNG thêm entity/repository/service nào khác vào package này. Nó chứa đúng một interface port và
// không có gì khác — cùng kỷ luật `task/rank/package-info.java` đã ghi cho port đầu tiên của dự án.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.tenant.audit;
