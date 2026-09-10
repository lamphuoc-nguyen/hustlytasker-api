package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.billing.service.Entitlements;

import java.time.LocalDateTime;
import java.util.Set;

/** "Hôm nay tổ chức được làm gì" — cho banner/khoá UI. Mọi thành viên profile đọc được; không lộ id bên cổng. */
public record EntitlementsResponse(
        String profileId,
        boolean hasSubscription,
        boolean isOwner,
        PlanCode planCode,
        EntitlementStatus status,
        boolean trialing,
        boolean readOnly,
        boolean enforced,
        LocalDateTime enforcementStart,
        Set<String> features,
        Integer seatLimit,
        Long storageLimitBytes,
        Integer invoicesPerMonth,
        Integer portalClients,
        Integer profilesIncluded,
        LocalDateTime effectiveEnd,
        Integer daysLeft,
        LocalDateTime graceEndsAt
) {
    public static EntitlementsResponse from(Entitlements e) {
        boolean owner = e.ownerProfileId() != null && e.ownerProfileId().equals(e.profileId());
        return new EntitlementsResponse(e.profileId(), e.hasSubscription(), owner, e.planCode(), e.status(),
                e.trialing(), e.writeBlocked(), e.enforced(), e.enforcementStart(), e.features(), e.seatLimit(),
                e.storageLimitBytes(), e.invoicesPerMonth(), e.portalClients(), e.profilesIncluded(),
                e.effectiveEnd(), e.daysLeft(), e.graceEndsAt());
    }
}
