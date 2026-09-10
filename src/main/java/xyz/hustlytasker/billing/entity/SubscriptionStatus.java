package xyz.hustlytasker.billing.entity;

/**
 * F17 §4 — máy trạng thái THÔ ghi trên {@code PlanSubscription.status}. Đây là trạng thái do cổng/nguồn ghi
 * báo về; <b>quyền dùng thực tế</b> ({@code ACTIVE} / {@code GRACE} chỉ-đọc / {@code LOCKED}) là thứ DẪN XUẤT
 * từ {@code (status, trialEndsAt, currentPeriodEnd, overrideUntil, now)} ở tầng service (A2 → §4, khuôn
 * legacy {@code derive.ts}) — sweep chậm một ngày không được khoá khách sớm, và override vĩnh viễn không có
 * {@code currentPeriodEnd} nào cả.
 *
 * <ul>
 *   <li>{@code PENDING} — đã tạo checkout, chưa có webhook về. Redirect của người dùng KHÔNG được tin (§3.4).</li>
 *   <li>{@code TRIALING} — D3.1: dùng thử TRÊN gói đã chọn; trần đọc theo {@code (plan, status)} (D3.2).</li>
 *   <li>{@code ACTIVE} / {@code PAST_DUE} / {@code CANCELED} / {@code EXPIRED} — theo webhook Paddle; chuyển
 *       trạng thái bằng CAS, chỉ từ webhook, trừ hai ngoại lệ có chủ ý (nhập code, cấp override — audit).</li>
 * </ul>
 *
 * <p>Lưu {@code text} + CHECK (V17), không phải enum Postgres — cùng lý do với {@link PlanCode}.
 */
public enum SubscriptionStatus {
    PENDING,
    TRIALING,
    ACTIVE,
    PAST_DUE,
    CANCELED,
    EXPIRED
}
