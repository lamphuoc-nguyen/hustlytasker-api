package xyz.hustlytasker.billing.service;

/**
 * Quyền dùng THỰC TẾ của một profile hôm nay — DẪN XUẤT (A2 → §4, legacy {@code derive.ts}), không phải cột
 * {@code PlanSubscription.status}. Ba giá trị, đúng ba hành vi:
 * <ul>
 *   <li>{@code ACTIVE} — đọc + ghi, trần theo gói (hoặc override).</li>
 *   <li>{@code GRACE} — D6: hết hiệu lực, <b>chỉ-đọc</b> {@code graceDays} ngày, vẫn THẤY mọi tính năng gói cũ
 *       (đúng lời hứa "xem + tải 30 ngày"), chỉ ghi bị {@code assertWriteAllowed} chặn.</li>
 *   <li>{@code LOCKED} — không có gói / hết GRACE: chỉ-đọc, không tính năng nào.</li>
 * </ul>
 * Trước {@code app.billing.enforcement-start} mọi gate CHO QUA bất kể giá trị này ({@link Entitlements#enforced()}).
 */
public enum EntitlementStatus {
    ACTIVE,
    GRACE,
    LOCKED
}
