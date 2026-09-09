package xyz.hustlytasker.billing.service;

/**
 * §3.3: cổng gọi webhook về → xác thực chữ ký (controller) → {@link #recordWebhook} ({@code insertIfAbsent}) →
 * listener gọi {@link #applyWebhook} → handler → {@code markProcessed} (CAS). Hai nửa tách rời có chủ ý: nửa
 * đầu chạy trong request của cổng và phải trả 200 nhanh; nửa sau chạy async qua event publication (V6), được
 * sweep phát lại nếu hỏng.
 */
public interface BillingWebhookService {

    /**
     * Ghi sổ một body đã xác minh chữ ký. {@code true} = mới, đã phát {@code BillingWebhookReceivedEvent};
     * {@code false} = id đã có trong sổ (cổng retry) — chỉ ack, không xử lý lại.
     */
    boolean recordWebhook(String rawBody);

    /**
     * Áp dụng một webhook đã ghi sổ. No-op nếu đã {@code processedAt}. Handler ném ⇒ dòng ở lại
     * {@code processedAt = NULL}, sweep (BillingJanitor) phát lại sau ≥1h, thư chết sau 7 ngày (log WARN, giữ dòng).
     */
    void applyWebhook(String webhookEventId);
}
