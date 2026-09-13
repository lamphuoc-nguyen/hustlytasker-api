package xyz.hustlytasker.billing.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

/** Adapter của {@code tenant::quota} — xem package-info bên tenant. */
@Component
@RequiredArgsConstructor
public class TenantQuotaPortAdapter implements ProfileQuotaPort {

    private final EntitlementsService entitlementsService;
    private final QuotaService quotaService;

    @Override
    public void assertWriteAllowed(String profileId) {
        entitlementsService.assertWriteAllowed(profileId);
    }

    @Override
    public void assertCanAddSeat(String profileId) {
        quotaService.assertCanAddSeat(profileId);
    }

    @Override
    public void requireFeature(String profileId, String feature) {
        entitlementsService.requireFeature(profileId, feature);
    }

    @Override
    public void assertWriteAllowedUnlessNeverSubscribed(String profileId) {
        Entitlements ent = entitlementsService.getEntitlements(profileId);
        if (!ent.enforced()) {
            return;
        }
        if (ent.status() == EntitlementStatus.GRACE) {
            throw new AppException(ErrorCode.BILLING_READ_ONLY);
        }
        if (ent.status() == EntitlementStatus.LOCKED && ent.hasSubscription()) {
            throw new AppException(ErrorCode.BILLING_LOCKED);
        }
    }

    @Override
    public void assertStaffAccessAllowed(String profileId) {
        entitlementsService.assertStaffAccessAllowed(profileId);
    }
}
