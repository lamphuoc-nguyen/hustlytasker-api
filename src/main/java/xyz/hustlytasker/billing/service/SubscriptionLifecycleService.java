package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.gateway.GatewayEvent;
import xyz.hustlytasker.webhook.entity.WebhookEvent;

/**
 * §4 — máy trạng thái thuê bao. Điểm vào DUY NHẤT từ webhook là {@link #applyGatewayEvent}; hai ngoại lệ có chủ ý
 * (nhập code, override) có method riêng ở Giai đoạn D và ghi {@code SubscriptionEvent} với {@code source} tương ứng.
 *
 * <p>Giai đoạn C1 chỉ khai interface + một impl đánh dấu "chưa xử lý"; thân thật là Giai đoạn D.
 */
public interface SubscriptionLifecycleService {

    /**
     * {@code true} = sự kiện đã được áp (hoặc cố ý bỏ qua vì không liên quan) và sổ có thể đánh
     * {@code processedAt}; {@code false} = chưa xử lý được, để dòng lại cho sweep phát lại.
     */
    boolean applyGatewayEvent(GatewayEvent event, WebhookEvent ledgerRow);
}
