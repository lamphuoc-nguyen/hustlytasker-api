package xyz.hustlytasker.billing.event;

/**
 * Một webhook cổng thanh toán vừa được GHI SỔ ({@code WebhookEvent}, provider = paddle/fake) — mang đúng một id;
 * nội dung nằm trong bảng, listener đọc lại từ đó. Cùng khuôn {@code MuxWebhookReceivedEvent} của F06, và cùng
 * lý do sweep re-enqueue phát lại chính event này (idempotent theo cấu tạo: CAS {@code markProcessed}).
 */
public record BillingWebhookReceivedEvent(String webhookEventId) {
}
