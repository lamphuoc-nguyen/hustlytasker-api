package xyz.hustlytasker.billing.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.dto.request.CreateRedemptionCodeRequest;
import xyz.hustlytasker.billing.dto.request.OverrideRequest;
import xyz.hustlytasker.billing.dto.response.GatewayTransactionResponse;
import xyz.hustlytasker.billing.dto.response.RedemptionCodeResponse;
import xyz.hustlytasker.billing.dto.response.SubscriptionResponse;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionEvent;
import xyz.hustlytasker.billing.entity.SubscriptionEventSource;
import xyz.hustlytasker.billing.repository.GatewayTransactionRepository;
import xyz.hustlytasker.billing.repository.PlanRedemptionCodeRepository;
import xyz.hustlytasker.billing.dto.request.PlanPricesRequest;
import xyz.hustlytasker.billing.dto.response.PlanAdminResponse;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.gateway.GatewayPrice;
import xyz.hustlytasker.billing.gateway.PaymentGateway;
import xyz.hustlytasker.billing.repository.PlanRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.billing.repository.SubscriptionEventRepository;
import xyz.hustlytasker.billing.service.BillingAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.billing.audit.BillingAuditPort;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.security.SecureRandom;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingAdminServiceImpl implements BillingAdminService {

    /** A–Z + 2–9, bỏ 0/O/1/I/L — gõ tay không nhầm (khuôn legacy). 12 ký tự ⇒ 30^12 ≈ 5·10^17. */
    private static final char[] ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int CODE_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PlanRepository planRepository;
    private final PlanRedemptionCodeRepository codeRepository;
    private final PlanSubscriptionRepository subscriptionRepository;
    private final SubscriptionEventRepository eventRepository;
    private final GatewayTransactionRepository transactionRepository;
    private final BillingAuditPort auditPort;
    /** Đọc số tiền về từ cổng — admin không gõ tiền (2026-09-10). */
    private final PaymentGateway gateway;
    private final Clock clock;

    @Override
    @Transactional
    public RedemptionCodeResponse createCode(String adminUserId, CreateRedemptionCodeRequest request) {
        requireSystemAdmin(adminUserId);
        if (!planRepository.existsById(request.planCode())) {
            throw new AppException(ErrorCode.BILLING_PLAN_NOT_FOUND);
        }
        String code;
        do {
            code = randomCode();
        } while (codeRepository.existsByCode(code));
        PlanRedemptionCode saved = codeRepository.save(PlanRedemptionCode.builder()
                .code(code).planCode(request.planCode()).durationDays(request.durationDays())
                .maxUses(request.maxUsesOrOne()).redeemExpiresAt(request.redeemExpiresAt())
                .note(request.note().trim()).createdById(adminUserId).createdAt(LocalDateTime.now(clock)).build());
        audit(null, adminUserId, "billing.code_created", "PlanRedemptionCode", saved.getId());
        return RedemptionCodeResponse.from(saved);
    }

    @Override
    @Transactional
    public RedemptionCodeResponse revokeCode(String adminUserId, String codeId) {
        requireSystemAdmin(adminUserId);
        PlanRedemptionCode rc = codeRepository.findById(codeId).orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));
        if (rc.getRevokedAt() == null) {
            rc.setRevokedAt(LocalDateTime.now(clock));
            codeRepository.save(rc);
            audit(null, adminUserId, "billing.code_revoked", "PlanRedemptionCode", rc.getId());
        }
        return RedemptionCodeResponse.from(rc);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RedemptionCodeResponse> listCodes(String adminUserId, int limit) {
        requireSystemAdmin(adminUserId);
        return codeRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, clamp(limit)))
                .stream().map(RedemptionCodeResponse::from).toList();
    }

    @Override
    @Transactional
    public SubscriptionResponse grantOverride(String adminUserId, String subscriptionId, OverrideRequest request) {
        requireSystemAdmin(adminUserId);
        if (request.seats() == null && request.storageBytes() == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        PlanSubscription s = load(subscriptionId);
        s.setOverrideSeats(request.seats());
        s.setOverrideStorageBytes(request.storageBytes());
        s.setOverrideUntil(request.until());
        s.setOverrideNote(request.note().trim());
        subscriptionRepository.save(s);
        LocalDateTime now = LocalDateTime.now(clock);
        eventRepository.save(SubscriptionEvent.builder()
                .subscriptionId(s.getId()).profileId(s.getOwnerProfileId()).type("override_granted")
                .fromStatus(s.getStatus()).toStatus(s.getStatus()).source(SubscriptionEventSource.OVERRIDE)
                .note("seats=" + request.seats() + ";storage=" + request.storageBytes() + ";until=" + request.until()
                        + ";by=" + adminUserId + ";note=" + request.note().trim())
                .occurredAt(now).build());
        audit(s.getOwnerProfileId(), adminUserId, "billing.override_granted", "PlanSubscription", s.getId());
        return SubscriptionResponse.from(s);
    }

    @Override
    @Transactional
    public SubscriptionResponse clearOverride(String adminUserId, String subscriptionId) {
        requireSystemAdmin(adminUserId);
        PlanSubscription s = load(subscriptionId);
        s.setOverrideSeats(null);
        s.setOverrideStorageBytes(null);
        s.setOverrideUntil(null);
        s.setOverrideNote(null);
        subscriptionRepository.save(s);
        eventRepository.save(SubscriptionEvent.builder()
                .subscriptionId(s.getId()).profileId(s.getOwnerProfileId()).type("override_cleared")
                .fromStatus(s.getStatus()).toStatus(s.getStatus()).source(SubscriptionEventSource.OVERRIDE)
                .note("by=" + adminUserId).occurredAt(LocalDateTime.now(clock)).build());
        audit(s.getOwnerProfileId(), adminUserId, "billing.override_cleared", "PlanSubscription", s.getId());
        return SubscriptionResponse.from(s);
    }

    @Override
    @Transactional(readOnly = true)
    public SubscriptionResponse getSubscriptionOfProfile(String adminUserId, String profileId) {
        requireSystemAdmin(adminUserId);
        return subscriptionRepository.findByMemberProfileId(profileId).map(SubscriptionResponse::from)
                .orElseThrow(() -> new AppException(ErrorCode.BILLING_SUBSCRIPTION_NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    public List<GatewayTransactionResponse> listUnmatchedTransactions(String adminUserId, int limit) {
        requireSystemAdmin(adminUserId);
        return transactionRepository.findBySubscriptionIdIsNullOrderByOccurredAtDesc(PageRequest.of(0, clamp(limit)))
                .stream().map(GatewayTransactionResponse::from).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PlanAdminResponse> listPlans(String adminUserId) {
        requireSystemAdmin(adminUserId);
        return planRepository.findAllByOrderBySortOrderAsc().stream().map(PlanAdminResponse::from).toList();
    }

    /**
     * Đọc cả 4 dòng giá về TRƯỚC, kiểm hết, rồi mới ghi — không ghi dần từng id.
     *
     * <p>Vì sao "kiểm hết rồi mới ghi": nếu ghi dần, một id thứ tư sai sẽ để lại gói ở trạng thái nối nửa
     * vời — bán được theo tháng, chết giữa luồng khi khách chọn năm. Kiểm trước thì lượt hỏng không để lại
     * dấu vết nào.
     *
     * <p>Số tiền lấy từ chính câu trả lời của cổng: {@code monthlyUsd} = giá tháng; {@code annualMonthlyUsd}
     * = giá năm <b>chia 12</b> (bảng giá hiển thị theo "mỗi tháng khi trả năm", còn Paddle tính trọn năm);
     * {@code extraSeatUsd} = giá ghế theo tháng.
     */
    @Override
    @Transactional
    public PlanAdminResponse setPlanPrices(String adminUserId, PlanCode planCode, PlanPricesRequest request) {
        requireSystemAdmin(adminUserId);
        Plan plan = planRepository.findById(planCode)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));

        GatewayPrice month = requirePrice(request.monthPriceId(), BillingInterval.MONTH);
        GatewayPrice year = requirePrice(request.yearPriceId(), BillingInterval.YEAR);
        GatewayPrice seatMonth = requirePrice(request.seatMonthPriceId(), BillingInterval.MONTH);
        GatewayPrice seatYear = requirePrice(request.seatYearPriceId(), BillingInterval.YEAR);

        plan.setPaddlePriceIdMonth(month.priceId());
        plan.setPaddlePriceIdYear(year.priceId());
        plan.setPaddleSeatPriceIdMonth(seatMonth.priceId());
        plan.setPaddleSeatPriceIdYear(seatYear.priceId());
        plan.setMonthlyUsd(month.amount());
        plan.setAnnualMonthlyUsd(year.amount().divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP));
        plan.setExtraSeatUsd(seatMonth.amount());
        plan.setPriceSyncedAt(LocalDateTime.now(clock));
        Plan saved = planRepository.save(plan);

        audit(null, adminUserId, "billing.plan_prices_configured", "Plan", planCode.name());
        log.info("F17: gói {} nối catalog {} — tháng {} ({}), năm {} ({}), ghế {}/{}", planCode,
                gateway.providerName(), month.priceId(), month.amount(), year.priceId(), year.amount(),
                seatMonth.priceId(), seatYear.priceId());
        return PlanAdminResponse.from(saved);
    }

    /** Cổng không có id ⇒ 1285; id có thật nhưng sai chu kỳ ⇒ 1286 (bán gói năm với giá tháng). */
    private GatewayPrice requirePrice(String priceId, BillingInterval expected) {
        GatewayPrice price = gateway.fetchPrice(priceId)
                .orElseThrow(() -> new AppException(ErrorCode.BILLING_PRICE_NOT_FOUND));
        if (price.interval() != expected) {
            log.warn("F17: price {} có chu kỳ {} nhưng đang được gán vào ô {}", priceId, price.interval(), expected);
            throw new AppException(ErrorCode.BILLING_PRICE_INTERVAL_MISMATCH);
        }
        return price;
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private void requireSystemAdmin(String userId) {
        User u = userRepository.findById(userId).orElseThrow(() -> new AppException(ErrorCode.USER_NOT_FOUND));
        if (u.getRole() != UserRole.ADMIN) {
            throw new AppException(ErrorCode.FORBIDDEN);
        }
    }

    private PlanSubscription load(String subscriptionId) {
        return subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> new AppException(ErrorCode.BILLING_SUBSCRIPTION_NOT_FOUND));
    }

    /** G1 (F): {@code limit ≤ 0} làm {@code PageRequest.of} ném IllegalArgumentException ⇒ 500; kẹp về [1, 200]. */
    private static int clamp(int limit) {
        return Math.max(1, Math.min(limit, 200));
    }

    private static String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }

    private void audit(String profileId, String actorUserId, String action, String targetType, String targetId) {
        try {
            auditPort.record(profileId, actorUserId, action, targetType, targetId);
        } catch (RuntimeException e) {
            log.warn("billing.audit_write_failed action={}", action, e);
        }
    }
}
