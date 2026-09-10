package xyz.hustlytasker.billing.entity;

/**
 * Ai gây ra một dòng {@code SubscriptionEvent}. §4 nói "chỉ webhook mới đổi trạng thái" — cột này là chỗ
 * ghi lại hai ngoại lệ có chủ ý (A2 →, 2026-09-09) để đối soát D8 phân biệt được "Paddle nói" với "ta nói".
 */
public enum SubscriptionEventSource {
    /** Webhook Paddle (hoặc adapter giả khi {@code app.billing.mock=true}). */
    WEBHOOK,
    /** Nhập gift/trial code (Q-A2-2). */
    CODE,
    /** ADMIN hệ thống cấp/gỡ override (Q-A2-4). */
    OVERRIDE,
    /** Sweep đối soát / cron chuyển trạng thái theo thời gian (hết thử, hết GRACE). */
    SYSTEM,
    /** Người dùng tự thao tác (huỷ, đổi gói) — luôn đi kèm một webhook xác nhận sau đó. */
    USER
}
