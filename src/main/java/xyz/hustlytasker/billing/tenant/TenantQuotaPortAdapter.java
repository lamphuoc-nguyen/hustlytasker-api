package xyz.hustlytasker.billing.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.QuotaService;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;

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
}
