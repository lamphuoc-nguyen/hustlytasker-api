// P8 Giai đoạn B (2026-09-05) — port audit thứ TƯ của dự án, và là bản sao chính xác của lý lẽ
// `tenant::audit` (F16 D7): `portal` đã khai `user::entity`/`user::repository` trong
// allowedDependencies của nó từ F11, nên một cạnh `user -> portal::audit` sẽ ĐÓNG VÒNG
// `user <-> portal` và ModulithTest đỏ ngay — bất kể NamedInterface. Nên `user` khai port,
// `portal` (chủ sở hữu bảng `AuditLog`) implement. Đầy đủ lý lẽ ở javadoc `UserAuditPort`.
//
// ⚠️ `user` là module bị phụ thuộc NHIỀU NHẤT của dự án (auth, finance, notification, payroll,
// portal, task đều khai `user::entity`), nên nó gần như không bao giờ được phép phụ thuộc ngược
// vào ai. Mọi nhu cầu "user cần gọi sang module khác" sau này phải đi qua port như thế này.
//
// KHÔNG thêm entity/repository/service nào khác vào package này — đúng kỷ luật
// `tenant/audit/package-info.java` và `task/rank/package-info.java` đã ghi.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.user.audit;
