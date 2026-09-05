// P8 Giai đoạn C (2026-09-05) — port audit thứ NĂM của dự án, cùng lý lẽ `user::audit` (Giai đoạn B)
// và `tenant::audit` (F16 D7): `portal` đã khai `auth::service` trong allowedDependencies của nó, nên
// cạnh `auth -> portal::audit` sẽ ĐÓNG VÒNG `auth <-> portal` và ModulithTest đỏ ngay. Đầy đủ lý lẽ ở
// javadoc `AuthAuditPort`.
//
// KHÔNG thêm entity/repository/service nào khác vào package này — đúng kỷ luật
// `tenant/audit/package-info.java` và `user/audit/package-info.java` đã ghi.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.auth.audit;
