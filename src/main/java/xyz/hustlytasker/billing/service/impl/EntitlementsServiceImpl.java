package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsCalculator;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class EntitlementsServiceImpl implements EntitlementsService {

    private final PlanSubscriptionRepository subscriptionRepository;
    private final PlanRepository planRepository;
    private final BillingProperties properties;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Entitlements getEntitlements(String profileId) {
        PlanSubscription sub = subscriptionRepository.findByMemberProfileId(profileId).orElse(null);
        Plan plan = sub == null ? null : planRepository.findById(sub.getPlanCode()).orElse(null);
        return EntitlementsCalculator.derive(profileId, sub, plan, LocalDateTime.now(clock),
                properties.getEnforcementStart(), properties.getGraceDays());
    }

    @Override
    @Transactional(readOnly = true)
    public Entitlements assertWriteAllowed(String profileId) {
        Entitlements ent = getEntitlements(profileId);
        if (!ent.enforced()) {
            return ent;
        }
        if (ent.status() == EntitlementStatus.GRACE) {
            throw new AppException(ErrorCode.BILLING_READ_ONLY);
        }
        if (ent.status() == EntitlementStatus.LOCKED) {
            throw new AppException(ErrorCode.BILLING_LOCKED);
        }
        return ent;
    }

    @Override
    @Transactional(readOnly = true)
    public Entitlements requireFeature(String profileId, String feature) {
        Entitlements ent = getEntitlements(profileId);
        if (!ent.enforced()) {
            return ent;
        }
        if (ent.isLocked()) {
            throw new AppException(ErrorCode.BILLING_LOCKED);
        }
        if (!ent.hasFeature(feature)) {
            throw new AppException(ErrorCode.BILLING_FEATURE_NOT_IN_PLAN);
        }
        return ent;
    }
}
