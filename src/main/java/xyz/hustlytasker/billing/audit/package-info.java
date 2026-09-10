// F17 Giai đoạn E — port audit THỨ TƯ của dự án, sau `tenant::audit` / `user::audit` / `auth::audit`. Sinh ra vì
// `billing` đã phụ thuộc `portal::audit` (Giai đoạn B–D) trong khi Giai đoạn E cần `portal -> billing::service`
// (gate CLIENT_INTAKE, khách portal) — hai chiều cùng lúc là một vòng, Modulith từ chối thẳng. Nên lật chiều:
// `billing` khai port, `portal` (chủ bảng AuditLog) implement (`portal.audit.BillingAuditPortAdapter`).
//
// ⚠️ Javadoc `AuthAuditPort` đã cảnh báo: "nếu cần cái thứ TƯ, hãy nâng interface lên `common` thay vì chép tiếp".
// Đây chính là cái thứ tư. KHÔNG nâng trong F17 (đụng code đang chạy của ba module) — ghi thành task riêng ở
// OPEN_ITEMS §2, cùng nhóm với D13 (tổng quát hoá lá chắn cho 5 entity cũ).
@org.springframework.modulith.NamedInterface("audit")
package xyz.hustlytasker.billing.audit;
