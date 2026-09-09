package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.billing.audit.BillingAuditPort;

/**
 * F17 Giai đoạn E — adapter thứ tư cùng khuôn {@link TenantAuditPortAdapter} / {@link UserAuditPortAdapter} /
 * {@link AuthAuditPortAdapter}. Xem {@code billing/audit/package-info.java} về vì sao cần và về việc nâng lên
 * {@code common} là task riêng.
 */
@Component
@RequiredArgsConstructor
public class BillingAuditPortAdapter implements BillingAuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String profileId, String actorUserId, String action, String targetType, String targetId) {
        auditLogService.record(null, profileId, actorUserId, action, targetType, targetId);
    }
}
