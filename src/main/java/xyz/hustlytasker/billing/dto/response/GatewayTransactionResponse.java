package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.GatewayTransaction;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record GatewayTransactionResponse(
        String id,
        String provider,
        String providerTransactionId,
        String subscriptionId,
        String profileId,
        BigDecimal amount,
        String currency,
        String status,
        LocalDateTime occurredAt,
        LocalDateTime matchedAt
) {
    public static GatewayTransactionResponse from(GatewayTransaction t) {
        return new GatewayTransactionResponse(t.getId(), t.getProvider(), t.getProviderTransactionId(),
                t.getSubscriptionId(), t.getProfileId(), t.getAmount(), t.getCurrency(), t.getStatus(),
                t.getOccurredAt(), t.getMatchedAt());
    }
}
