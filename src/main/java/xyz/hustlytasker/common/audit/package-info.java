// OC D11 (OPEN_ITEMS N23, 2026-09-22) — NamedInterface `common::audit`: MỘT port ghi audit cho mọi module, thay cho năm port
// giống hệt nhau (`tenant::audit` F16 D7, `user::audit` P8 B, `auth::audit` P8 C, `billing::audit` F17 E, `task::audit` AF G).
// Javadoc `AuthAuditPort` cũ đã đòi đúng việc này "khi tới cái thứ tư"; cái thứ năm (task) là lúc trả nợ.
//
// `common` không phụ thuộc module nào nên cạnh `X -> common::audit` không bao giờ đóng vòng; `portal` — chủ bảng `AuditLog` —
// implement đúng MỘT lần (`portal.audit.AuditPortAdapter`). Chỉ interface port ở đây, không entity/repository/service.
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.common.audit;
