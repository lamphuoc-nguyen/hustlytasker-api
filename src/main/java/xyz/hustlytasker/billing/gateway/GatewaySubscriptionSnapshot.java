package xyz.hustlytasker.billing.gateway;

import java.time.LocalDateTime;

/**
 * Ảnh chụp trạng thái một subscription BÊN CỔNG cho sweep đối soát D8. {@code status} là chuỗi của cổng
 * (Paddle: {@code active} / {@code trialing} / {@code past_due} / {@code paused} / {@code canceled}) — ánh xạ sang
 * {@code SubscriptionStatus} là việc của sweep, không phải của adapter, để log WARN in được cả hai phía nguyên văn.
 */
public record GatewaySubscriptionSnapshot(
        String gatewaySubscriptionId,
        String gatewayCustomerId,
        String status,
        LocalDateTime currentPeriodEnd,
        LocalDateTime canceledAt
) {
}
