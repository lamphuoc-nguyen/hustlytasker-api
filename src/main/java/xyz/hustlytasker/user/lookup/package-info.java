// OC B2 (2026-09-17) — port thứ HAI của `user`, cùng lý lẽ `user/audit/package-info.java`: `user` là module bị phụ thuộc
// nhiều nhất nên không được gọi ngược sang `tenant`/`auth`. `tenant` implement (`UserLookupGuardAdapter`).
// KHÔNG thêm entity/repository/service nào khác vào package này.
@org.springframework.modulith.NamedInterface("lookup")
package xyz.hustlytasker.user.lookup;
