package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;

import java.time.LocalDateTime;

public record SubscriptionEventResponse(
        String id,
        String type,
        SubscriptionStatus fromStatus,
        SubscriptionStatus toStatus,
        SubscriptionEventSource source,
        String note,
        LocalDateTime occurredAt
) {
    public static SubscriptionEventResponse from(SubscriptionEvent e) {
        return new SubscriptionEventResponse(e.getId(), e.getType(), e.getFromStatus(), e.getToStatus(),
                e.getSource(), e.getNote(), e.getOccurredAt());
    }
}
