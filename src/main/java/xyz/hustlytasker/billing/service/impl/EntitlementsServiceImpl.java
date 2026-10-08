package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.service.EntitlementStatus;
import xyz.hustlytasker.billing.service.Entitlements;
import xyz.hustlytasker.billing.service.EntitlementsCalculator;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

@Service
@RequiredArgsConstructor
@Slf4j
public class EntitlementsServiceImpl implements EntitlementsService {

    /**
     * Gói dùng để tính quyền — <b>không phải lúc nào cũng bằng {@code sub.getPlanCode()}</b>.
     *
     * <p><b>Đọc kỹ trước khi tưởng là bug (H24, 2026-09-10):</b> sau một lượt xuống gói, {@code planCode} đi
     * theo Paddle NGAY (Paddle không hoãn được đổi gói), nhưng khách đã trả tiền trọn kỳ gói cao nên quyền
     * vẫn tính theo gói cũ tới {@code effectivePlanFrom}. Thấy {@code planCode = STUDIO} mà quota nới theo
     * AGENCY là <b>trạng thái chuyển tiếp có chủ đích</b>, và dòng log dưới đây nói đúng điều đó.
     */
    private PlanCode effectivePlanCode(PlanSubscription sub) {
        PlanCode effective = sub.effectivePlanCodeAt(LocalDateTime.now(clock));
        if (effective != sub.getPlanCode()) {
            log.info("F17 H24: {} tính quyền theo gói GIỮ LẠI {} (gói cổng: {}) tới {} — chuyển tiếp có chủ đích",
                    sub.getId(), effective, sub.getPlanCode(), sub.getEffectivePlanFrom());
        }
        return effective;
    }


    private final PlanSubscriptionRepository subscriptionRepository;
    private final PlanRepository planRepository;
    /** BG4 — chỉ dùng cho {@link #retentionDaysByProfile()}. */
    private final PlanSubscriptionMemberRepository memberRepository;
    private final BillingProperties properties;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Entitlements getEntitlements(String profileId) {
        PlanSubscription sub = subscriptionRepository.findByMemberProfileId(profileId).orElse(null);
        Plan plan = sub == null ? null : planRepository.findById(effectivePlanCode(sub)).orElse(null);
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

    /**
     * BG4 (D-BG-5) — xem javadoc interface. Ba câu đọc (thành viên pool → thuê bao → bảng gói) rồi CÙNG phép dẫn xuất
     * {@link EntitlementsCalculator#derive} cho từng profile, nên ACTIVE/GRACE/LOCKED và H24 không thể lệch với
     * {@link #getEntitlements}. Profile mà thuê bao/gói không nạp được thì bỏ qua (không có gói hiệu lực), không ném.
     */
    @Override
    @Transactional(readOnly = true)
    public Map<String, Integer> retentionDaysByProfile() {
        List<PlanSubscriptionMember> members = memberRepository.findAllForRetentionSweep();
        if (members.isEmpty()) {
            return Map.of();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Set<String> subscriptionIds = members.stream().map(PlanSubscriptionMember::getSubscriptionId).collect(Collectors.toSet());
        Map<String, PlanSubscription> subscriptions = subscriptionRepository.findAllByIdIn(subscriptionIds).stream()
                .collect(Collectors.toMap(PlanSubscription::getId, s -> s));
        Map<PlanCode, Plan> plans = planRepository.findAll().stream().collect(Collectors.toMap(Plan::getCode, p -> p));
        Map<String, Integer> out = new HashMap<>();
        for (PlanSubscriptionMember member : members) {
            PlanSubscription sub = subscriptions.get(member.getSubscriptionId());
            if (sub == null) {
                continue;
            }
            Plan plan = plans.get(effectivePlanCode(sub));
            Entitlements ent = EntitlementsCalculator.derive(member.getProfileId(), sub, plan, now,
                    properties.getEnforcementStart(), properties.getGraceDays());
            if (ent.retentionDays() != null) {
                out.put(member.getProfileId(), ent.retentionDays());
            }
        }
        return out;
    }

    private static final String STAFF_LOCK_ATTR = EntitlementsServiceImpl.class.getName() + ".staffLocked.";

    /** AF A3 — xem javadoc interface. Memo theo request: một request gọi guard 2–3 lần thì chỉ tính entitlements một lần. */
    @Override
    @Transactional(readOnly = true)
    public void assertStaffAccessAllowed(String profileId) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        String key = STAFF_LOCK_ATTR + profileId;
        Boolean locked = attrs == null ? null : (Boolean) attrs.getAttribute(key, RequestAttributes.SCOPE_REQUEST);
        if (locked == null) {
            Entitlements ent = getEntitlements(profileId);
            locked = ent.enforced() && ent.isLocked();
            if (attrs != null) {
                attrs.setAttribute(key, locked, RequestAttributes.SCOPE_REQUEST);
            }
        }
        if (locked) {
            throw new AppException(ErrorCode.BILLING_LOCKED);
        }
    }
}
