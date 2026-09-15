// AF G (2026-09-14) — mở NamedInterface này CÓ CHỦ ĐÍCH, cùng khuôn `tenant/audit/package-info.java` (F16 D7) và
// `user/audit` (P8 B): `portal` đã phụ thuộc `task::entity`/`task::repository`/`task::util`/`task::service`/`task::dto-*`,
// nên cạnh `task -> portal::audit` sẽ ĐÓNG VÒNG và ModulithTest đỏ ngay. Nên `task` khai port, `portal` (chủ sở hữu bảng
// `AuditLog`) implement — cạnh biên dịch duy nhất là `portal -> task::audit`, cùng chiều với cạnh đã có.
//
// KHÔNG thêm entity/repository/service nào khác vào package này. Nó chứa đúng một interface port và không có gì khác —
// cùng kỷ luật `task/rank/package-info.java` đã ghi cho port đầu tiên của dự án.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.task.audit;
