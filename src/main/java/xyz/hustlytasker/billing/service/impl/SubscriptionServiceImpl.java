package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.dto.request.CheckoutRequest;
import xyz.hustlytasker.billing.dto.request.StartTrialRequest;
import xyz.hustlytasker.billing.dto.response.CheckoutResponse;
import xyz.hustlytasker.billing.dto.response.EntitlementsResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionEventResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanCodeRedemption;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.gateway.CheckoutSession;
import xyz.hustlytasker.billing.gateway.CheckoutSpec;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.repository.PlanCodeRedemptionRepository;
import xyz.hustlytasker.billing.repository.PlanRedemptionCodeRepository;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.billing.service.SubscriptionService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.billing.audit.BillingAuditPort;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import xyz.hustlytasker.billing.repository.PlanTrialGrantRepository;

/**
 * Nửa NGƯỜI DÙNG của máy trạng thái §4. Hai nơi đổi {@code status} không qua webhook — {@link #startTrial} và
 * {@link #redeemCode} — là ngoại lệ có chủ ý (A2 → §4), mỗi lần ghi {@code SubscriptionEvent} với {@code source}
 * USER/CODE và một dòng {@code AuditLog} ({@code workspaceId = null}, {@code targetType = "PlanSubscription"},
 * hợp lệ nhờ V12/V14). Mọi thao tác khác chỉ GHI Ý ĐỊNH (PENDING, canceledAt, gọi cổng) và chờ webhook.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionServiceImpl implements SubscriptionService {

    private static final String TARGET_TYPE = "PlanSubscription";

    private final PlanRepository planRepository;
    private final PlanSubscriptionRepository subscriptionRepository;
    private final PlanSubscriptionMemberRepository memberRepository;
    private final SubscriptionEventRepository eventRepository;
    private final PlanRedemptionCodeRepository codeRepository;
    private final PlanCodeRedemptionRepository redemptionRepository;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    private final UserRepository userRepository;
    private final BillingAuditPort auditPort;
    private final PaymentGateway gateway;
    private final Clock clock;
    private final xyz.hustlytasker.billing.service.QuotaService quotaService;
    private final PlanTrialGrantRepository trialGrantRepository;

    @Value("${app.base-url:http://localhost:8080}")
    private String baseUrl;

    // ---- đọc ---------------------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public EntitlementsResponse getEntitlements(String userId, String profileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.USER);
        return EntitlementsResponse.from(entitlementsService.getEntitlements(profileId));
    }

    @Override
    @Transactional(readOnly = true)
    public xyz.hustlytasker.billing.dto.response.UsageResponse getUsage(String userId, String profileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.USER);
        return quotaService.getUsage(profileId);
    }

    @Override
    @Transactional(readOnly = true)
    public SubscriptionResponse getOwnedSubscription(String userId, String profileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        return SubscriptionResponse.from(loadOwned(profileId));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubscriptionEventResponse> listEvents(String userId, String profileId, int limit) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        // G1 (F): kẹp cả hai đầu — limit ≤ 0 làm PageRequest.of ném IllegalArgumentException ⇒ 500 thay vì 400.
        return eventRepository.findByProfileIdOrderByOccurredAtDesc(profileId, PageRequest.of(0, Math.max(1, Math.min(limit, 100))))
                .stream().map(SubscriptionEventResponse::from).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> customerPortalUrl(String userId, String profileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        PlanSubscription s = loadOwned(profileId);
        return s.getPaddleCustomerId() == null ? Optional.empty() : gateway.customerPortalUrl(s.getPaddleCustomerId());
    }

    // Mọi verifyAccess của module này là biến thể IgnoringLock (AF A3, D-AF-4): LOCKED khoá app nhân viên nhưng trang gói /
    // thanh toán phải MỞ — đó là đường duy nhất để mở khoá. Quyền (OWNER/USER) vẫn kiểm y như cũ.

    // ---- dùng thử / checkout ------------------------------------------------------------------------------

    @Override
    @Transactional
    public SubscriptionResponse startTrial(String userId, String profileId, StartTrialRequest request) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        ensureNoSubscription(profileId);
        // AF A1.7 (N43 (4), Q-AF-5 = (a)): một lần cho mỗi NGƯỞI — kiểm sớm cho lỗi đẹp, còn PK "userId" (V24) mới là hàng rào thật
        // (hai request song song ⇒ đúng một INSERT thắng, cái thua nhận cùng mã 1340 ở saveAndFlush bên dưới).
        if (trialGrantRepository.existsById(userId)) {
            throw new AppException(ErrorCode.BILLING_TRIAL_ALREADY_USED);
        }
        Plan plan = loadPlan(request.planCode());
        LocalDateTime now = LocalDateTime.now(clock);
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profileId).planCode(plan.getCode())
                .status(SubscriptionStatus.TRIALING).billingInterval(request.billingInterval())
                .trialEndsAt(now.plusDays(plan.getTrialDays()))
                .build());
        // INSERT … ON CONFLICT DO NOTHING (không phải save(): id tự gán ⇒ merge ⇒ UPDATE, không nổ PK). 0 dòng ⇒ người thua cuộc đua
        // hoặc pre-check bị lách; AppException rollback cả PlanSubscription vừa tạo.
        if (trialGrantRepository.insertIfAbsent(userId, profileId, s.getId(), now) == 0) {
            throw new AppException(ErrorCode.BILLING_TRIAL_ALREADY_USED);
        }
        memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(profileId).addedAt(now).build());
        recordEvent(s, "trial_started", null, SubscriptionStatus.TRIALING, SubscriptionEventSource.USER, null, now);
        audit(profileId, userId, "billing.trial_started", s.getId());
        return SubscriptionResponse.from(s);
    }

    @Override
    @Transactional
    public CheckoutResponse createCheckout(String userId, String profileId, CheckoutRequest request) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        Plan plan = loadPlan(request.planCode());
        assertSeatsWithinCap(plan, request.extraSeatsOrZero());
        LocalDateTime now = LocalDateTime.now(clock);

        Optional<PlanSubscription> existing = subscriptionRepository.findByOwnerProfileId(profileId);
        PlanSubscription s;
        if (existing.isEmpty()) {
            // Đang là thành viên pool của người khác thì không mua gói riêng được — rời pool trước.
            if (memberRepository.existsByProfileId(profileId)) {
                throw new AppException(ErrorCode.BILLING_SUBSCRIPTION_ALREADY_EXISTS);
            }
            s = subscriptionRepository.save(PlanSubscription.builder()
                    .ownerProfileId(profileId).planCode(plan.getCode()).status(SubscriptionStatus.PENDING)
                    .billingInterval(request.billingInterval()).purchasedSeats(request.extraSeatsOrZero()).build());
            memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(profileId).addedAt(now).build());
            recordEvent(s, "checkout_started", null, SubscriptionStatus.PENDING, SubscriptionEventSource.USER, null, now);
        } else {
            s = existing.get();
            if (s.getPaddleSubscriptionId() != null && s.getStatus() == SubscriptionStatus.ACTIVE) {
                throw new AppException(ErrorCode.BILLING_INVALID_PLAN_CHANGE); // dùng changePlan
            }
            // Đang thử / hết hạn / PENDING cũ / đã huỷ: checkout lại là hợp lệ — ghi ý định, status giữ nguyên
            // cho tới khi webhook về (TRIALING vẫn là TRIALING; PENDING vẫn PENDING).
            s.setPlanCode(plan.getCode());
            s.setBillingInterval(request.billingInterval());
            s.setPurchasedSeats(request.extraSeatsOrZero());
            subscriptionRepository.save(s);
            recordEvent(s, "checkout_started", s.getStatus(), s.getStatus(), SubscriptionEventSource.USER, null, now);
        }

        String email = userRepository.findById(userId).map(User::getEmail).orElse(null);
        CheckoutSession session;
        try {
            session = gateway.createCheckout(new CheckoutSpec(s.getId(), profileId, plan.getCode(),
                    request.billingInterval(), request.extraSeatsOrZero(), email,
                    baseUrl + "/billing/success", baseUrl + "/billing/cancel"));
        } catch (AppException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("F17: cổng {} lỗi khi tạo checkout cho {}", gateway.providerName(), s.getId(), e);
            throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
        }
        audit(profileId, userId, "billing.checkout_started", s.getId());
        return new CheckoutResponse(s.getId(), session.checkoutUrl());
    }

    @Override
    @Transactional
    public SubscriptionResponse changePlan(String userId, String profileId, CheckoutRequest request) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        PlanSubscription s = loadOwned(profileId);
        if (s.getPaddleSubscriptionId() == null || s.getStatus() != SubscriptionStatus.ACTIVE) {
            throw new AppException(ErrorCode.BILLING_INVALID_PLAN_CHANGE);
        }
        Plan target = loadPlan(request.planCode());
        assertSeatsWithinCap(target, request.extraSeatsOrZero());
        boolean upgrade = target.getCode().outranks(s.getPlanCode())
                || (target.getCode() == s.getPlanCode() && request.extraSeatsOrZero() > nz(s.getPurchasedSeats()));
        try {
            gateway.changePlan(s.getPaddleSubscriptionId(), target.getCode(), request.billingInterval(),
                    request.extraSeatsOrZero(), upgrade);
        } catch (AppException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("F17: cổng {} lỗi khi đổi gói {}", gateway.providerName(), s.getId(), e);
            throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (upgrade) {
            // D9: lên gói ⇒ quyền mới NGAY; webhook subscription.updated sẽ xác nhận lại cùng giá trị.
            s.setPlanCode(target.getCode());
            s.setBillingInterval(request.billingInterval());
            s.setPurchasedSeats(request.extraSeatsOrZero());
            subscriptionRepository.save(s);
            recordEvent(s, "plan_upgraded", s.getStatus(), s.getStatus(), SubscriptionEventSource.USER,
                    "to=" + target.getCode() + "/" + request.billingInterval() + "+" + request.extraSeatsOrZero(), now);
        } else {
            // H24 (chốt 2026-09-10, sau khi ĐO): Paddle đổi items NGAY, không hoãn được. Nhưng khách đã trả tiền
            // trọn kỳ gói cao, và D9 đã hứa "áp cuối kỳ". Nên: để `planCode` đi theo Paddle (webhook đọc theo id
            // giá), CÒN QUYỀN thì giữ ở gói cũ tới hết kỳ đã trả — "gói cũ áp tới ngày X, sau đó chuyển sang gói
            // mới". Cron sweep (b) cắt đúng mốc X, KHÔNG chờ webhook.
            if (s.getCurrentPeriodEnd() != null && s.getCurrentPeriodEnd().isAfter(now)) {
                s.setRetainedPlanCode(s.getPlanCode());
                s.setEffectivePlanFrom(s.getCurrentPeriodEnd());
                subscriptionRepository.save(s);
                log.info("F17 H24: {} xuống {} — GIỮ QUYỀN gói {} tới {} (chuyển tiếp có chủ đích, không phải lệch dữ liệu)",
                        s.getId(), target.getCode(), s.getPlanCode(), s.getCurrentPeriodEnd());
            }
            // D9: xuống gói áp CUỐI KỲ — DB giữ gói cũ tới khi webhook báo; khách có trọn kỳ để tự thu gọn (D6).
            recordEvent(s, "plan_downgrade_scheduled", s.getStatus(), s.getStatus(), SubscriptionEventSource.USER,
                    "to=" + target.getCode() + "/" + request.billingInterval() + "+" + request.extraSeatsOrZero(), now);
        }
        audit(profileId, userId, upgrade ? "billing.plan_upgraded" : "billing.plan_downgrade_scheduled", s.getId());
        return SubscriptionResponse.from(s);
    }

    @Override
    @Transactional
    public SubscriptionResponse cancel(String userId, String profileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        PlanSubscription s = loadOwned(profileId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (s.getPaddleSubscriptionId() != null) {
            try {
                gateway.cancelSubscription(s.getPaddleSubscriptionId(), true);
            } catch (AppException e) {
                throw e;
            } catch (RuntimeException e) {
                log.error("F17: cổng {} lỗi khi huỷ {}", gateway.providerName(), s.getId(), e);
                throw new AppException(ErrorCode.BILLING_GATEWAY_ERROR);
            }
            s.setCanceledAt(now);
            subscriptionRepository.save(s);
            recordEvent(s, "cancel_requested", s.getStatus(), s.getStatus(), SubscriptionEventSource.USER, null, now);
        } else {
            // Không có gì bên cổng (thử / code): huỷ là chuyện nội bộ — hiệu lực cuối kỳ như D9, cron (b) chuyển EXPIRED.
            SubscriptionStatus from = s.getStatus();
            s.setCanceledAt(now);
            s.setStatus(SubscriptionStatus.CANCELED);
            if (s.getCurrentPeriodEnd() == null) {
                s.setCurrentPeriodEnd(s.getTrialEndsAt() != null ? s.getTrialEndsAt() : now);
            }
            subscriptionRepository.save(s);
            recordEvent(s, "canceled", from, SubscriptionStatus.CANCELED, SubscriptionEventSource.USER, null, now);
        }
        audit(profileId, userId, "billing.cancel_requested", s.getId());
        return SubscriptionResponse.from(s);
    }

    // ---- code ----------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public SubscriptionResponse redeemCode(String userId, String profileId, String rawCode) {
        profileAccessService.verifyAccessIgnoringLock(userId, profileId, ProfileRole.OWNER);
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase();
        LocalDateTime now = LocalDateTime.now(clock);
        // Một mã lỗi cho mọi lý do (không tồn tại / thu hồi / hết hạn nhập / hết lượt) — chặn dò code.
        PlanRedemptionCode rc = codeRepository.findByCode(code).orElseThrow(() -> new AppException(ErrorCode.BILLING_CODE_INVALID));
        if (rc.getRevokedAt() != null || (rc.getRedeemExpiresAt() != null && now.isAfter(rc.getRedeemExpiresAt()))
                || rc.getUsedCount() >= rc.getMaxUses()) {
            throw new AppException(ErrorCode.BILLING_CODE_INVALID);
        }
        if (redemptionRepository.existsByCodeIdAndProfileId(rc.getId(), profileId)) {
            throw new AppException(ErrorCode.BILLING_CODE_ALREADY_REDEEMED);
        }
        Optional<PlanSubscription> existing = subscriptionRepository.findByOwnerProfileId(profileId);
        if (existing.isEmpty() && memberRepository.existsByProfileId(profileId)) {
            throw new AppException(ErrorCode.BILLING_SUBSCRIPTION_ALREADY_EXISTS);
        }
        if (existing.isPresent() && existing.get().getPaddleSubscriptionId() != null
                && existing.get().getStatus() == SubscriptionStatus.ACTIVE) {
            // Đang trả tiền thật qua cổng: code không cộng dồn được lên chu kỳ của Paddle — chặn tường minh.
            throw new AppException(ErrorCode.BILLING_INVALID_PLAN_CHANGE);
        }
        if (codeRepository.consumeOneUse(rc.getId()) == 0) {
            throw new AppException(ErrorCode.BILLING_CODE_INVALID);
        }

        PlanSubscription s;
        SubscriptionStatus from;
        if (existing.isEmpty()) {
            from = null;
            s = subscriptionRepository.save(PlanSubscription.builder()
                    .ownerProfileId(profileId).planCode(rc.getPlanCode()).status(SubscriptionStatus.ACTIVE)
                    .billingInterval(BillingInterval.MONTH)
                    .currentPeriodStart(now).currentPeriodEnd(now.plusDays(rc.getDurationDays())).build());
            memberRepository.save(PlanSubscriptionMember.builder().subscriptionId(s.getId()).profileId(profileId).addedAt(now).build());
        } else {
            s = existing.get();
            from = s.getStatus();
            LocalDateTime base = s.getCurrentPeriodEnd() != null && s.getCurrentPeriodEnd().isAfter(now)
                    ? s.getCurrentPeriodEnd() : now;
            s.setPlanCode(rc.getPlanCode());
            s.setStatus(SubscriptionStatus.ACTIVE);
            if (s.getCurrentPeriodStart() == null) {
                s.setCurrentPeriodStart(now);
            }
            s.setCurrentPeriodEnd(base.plusDays(rc.getDurationDays()));
            s.setGraceEndsAt(null);
            s.setCanceledAt(null);
            subscriptionRepository.save(s);
        }
        redemptionRepository.save(PlanCodeRedemption.builder()
                .codeId(rc.getId()).profileId(profileId).subscriptionId(s.getId()).redeemedAt(now).build());
        recordEvent(s, "code_redeemed", from, SubscriptionStatus.ACTIVE, SubscriptionEventSource.CODE,
                "code=" + rc.getId() + ";days=" + rc.getDurationDays(), now);
        audit(profileId, userId, "billing.code_redeemed", s.getId());
        return SubscriptionResponse.from(s);
    }

    // ---- pool ----------------------------------------------------------------------------------------------

    @Override
    @Transactional
    public void addPoolMember(String userId, String ownerProfileId, String memberProfileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, ownerProfileId, ProfileRole.OWNER);
        profileAccessService.verifyAccessIgnoringLock(userId, memberProfileId, ProfileRole.OWNER);
        PlanSubscription s = loadOwned(ownerProfileId);
        Plan plan = loadPlan(s.getPlanCode());
        if (memberRepository.existsByProfileId(memberProfileId) || subscriptionRepository.findByOwnerProfileId(memberProfileId).isPresent()) {
            throw new AppException(ErrorCode.BILLING_PROFILE_ALREADY_IN_POOL);
        }
        if (memberRepository.countBySubscriptionId(s.getId()) >= plan.getProfilesIncluded()) {
            throw new AppException(ErrorCode.BILLING_POOL_FULL);
        }
        memberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(memberProfileId).addedAt(LocalDateTime.now(clock)).build());
        // AF A1.6 (OPEN_ITEMS N43 (3)): slot pool không phải ghế — gắn một profile đông người là cộng thêm ghế không qua cổng
        // nào. Đếm lại ghế của cả pool SAU khi gắn (cùng transaction, Hibernate flush INSERT trước query); vượt ⇒ rollback.
        quotaService.assertSeatsWithinLimit(ownerProfileId);
        audit(ownerProfileId, userId, "billing.pool_member_added", memberProfileId);
    }

    @Override
    @Transactional
    public void removePoolMember(String userId, String ownerProfileId, String memberProfileId) {
        profileAccessService.verifyAccessIgnoringLock(userId, ownerProfileId, ProfileRole.OWNER);
        PlanSubscription s = loadOwned(ownerProfileId);
        if (ownerProfileId.equals(memberProfileId)) {
            throw new AppException(ErrorCode.BAD_REQUEST); // chủ gói không tự rời pool của mình — huỷ gói thay vì thế
        }
        if (memberRepository.deleteBySubscriptionIdAndProfileId(s.getId(), memberProfileId) == 0) {
            throw new AppException(ErrorCode.NOT_FOUND);
        }
        audit(ownerProfileId, userId, "billing.pool_member_removed", memberProfileId);
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private PlanSubscription loadOwned(String profileId) {
        return subscriptionRepository.findByOwnerProfileId(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.BILLING_SUBSCRIPTION_NOT_FOUND));
    }

    private Plan loadPlan(PlanCode code) {
        return planRepository.findById(code).orElseThrow(() -> new AppException(ErrorCode.BILLING_PLAN_NOT_FOUND));
    }

    private void ensureNoSubscription(String profileId) {
        if (subscriptionRepository.findByOwnerProfileId(profileId).isPresent() || memberRepository.existsByProfileId(profileId)) {
            throw new AppException(ErrorCode.BILLING_SUBSCRIPTION_ALREADY_EXISTS);
        }
    }

    private static void assertSeatsWithinCap(Plan plan, int extraSeats) {
        if (plan.getSeatsIncluded() + extraSeats > plan.getSeatCap()) {
            throw new AppException(ErrorCode.BILLING_SEAT_CAP_EXCEEDED);
        }
    }

    private void recordEvent(PlanSubscription s, String type, SubscriptionStatus from, SubscriptionStatus to,
                             SubscriptionEventSource source, String note, LocalDateTime at) {
        eventRepository.save(SubscriptionEvent.builder()
                .subscriptionId(s.getId()).profileId(s.getOwnerProfileId()).type(type)
                .fromStatus(from).toStatus(to).source(source).note(note).occurredAt(at).build());
    }

    private void audit(String profileId, String actorUserId, String action, String targetId) {
        try {
            auditPort.record(profileId, actorUserId, action, TARGET_TYPE, targetId);
        } catch (RuntimeException e) {
            log.warn("billing.audit_write_failed action={}", action, e);
        }
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
