package xyz.hustlytasker.billing.entity;

/**
 * F17 D3/D3.1 — đúng 3 gói bán. {@code TRIAL} KHÔNG phải gói (là trạng thái {@link SubscriptionStatus#TRIALING});
 * {@code FREE} KHÔNG tồn tại (legacy D1 2026-08-03 bỏ hẳn; "không có gói" = {@code LOCKED} khi công tắc tổng
 * bật); {@code ENTERPRISE} cấp bằng override tay trên một trong ba gói này, không phải hàng thứ tư.
 *
 * <p>Lưu DB dạng {@code text} + CHECK constraint (V17), KHÔNG phải enum Postgres — bài học F15 B: enum
 * Postgres ({@code NAMED_ENUM}) trói việc thêm giá trị vào một migration DDL riêng; text + CHECK lấy được
 * độ an toàn tương đương với chi phí đổi thấp hơn (V7 làm đúng thế cho {@code Task.status}).
 *
 * <p>Thứ tự khai báo LÀ thứ bậc gói (thấp → cao) — {@link #outranks(PlanCode)} dựa vào ordinal để phân biệt
 * lên gói/xuống gói (D9: lên = proration ngay, xuống = cuối kỳ). Đừng chèn giá trị vào giữa.
 */
public enum PlanCode {
    STUDIO,
    AGENCY,
    SCALE;

    public boolean outranks(PlanCode other) {
        return this.ordinal() > other.ordinal();
    }
}
