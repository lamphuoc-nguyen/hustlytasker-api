package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.util.PayoutMoney;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.same;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3, §4.5) — Record payment and Revert payment of one period, plus the V65
 * payout-currency choice. Replaces the cycle flow ({@code PayrollLock}, workspace month/year, client-sent figures).
 *
 * <p><b>Record payment</b> (Q1=B, Q4=B, VQ-04):
 * <ol>
 *   <li>Writer guards ({@link PayrollAccessGuard#requireWriter}), then the period's advisory lock, then the period (read
 *       after the lock: the committed state). OPEN -> 1355: payments are recorded against the Lock's snapshot.</li>
 *   <li>The editor must be in the snapshot — a TASK or ADJUSTMENT row, or a bonus (1199 otherwise). Membership is NOT
 *       required (plan §5 H2): a removed editor is still paid what the snapshot owes them.</li>
 *   <li>{@code computedBase} = Σ of the editor's items; the recorded base is it, or the admin's override with a reason (1607
 *       when the override differs and the reason is blank). Base below 0 is refused (1200): record 0 with a reason instead.</li>
 *   <li>Bonus = the period's {@code MonthlyBonus} (0 outside the tiers); total = base + bonus.</li>
 *   <li>Payout = total in the editor's payout currency at today's rate ({@link PayoutMoney#fromVnd}), the rate stored.</li>
 *   <li>A PAID row exists: same base, bonus, total and currency -> that row back, nothing written, no audit (a retry);
 *       different -> 1594 (revert first). A REVERTED row does not block: a new PAID row is written beside it.</li>
 * </ol>
 *
 * <p><b>Revert payment</b> (Q5=A): the PAID row becomes REVERTED with who/when/why, under the same advisory lock. Allowed in a
 * CLOSED period too: Close fixes the snapshot (items, ranks, bonuses), which a revert never touches, and late payments are
 * still recorded after Close (plan §2.1, §10.2) — so a wrong late payment must stay correctable. The audit is best-effort
 * (P7 F1 rule (a)): the REVERTED row with its stamps is itself the trace, unlike the old hard delete.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollPaymentServiceImpl implements PayrollPaymentService {

    private final PayrollAccessGuard accessGuard;
    private final PayrollRepository payrollRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final FxRateService fxRateService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    /** The figures of one payment, computed by the server (package-private for the unit tests). */
    record PaymentFigures(BigDecimal computedBase, BigDecimal base, String overrideReason, BigDecimal bonus,
                          BigDecimal total, BillingCurrency payoutCurrency, BigDecimal payoutRate, BigDecimal payoutAmount) {
    }

    /**
     * Q1=B / Q4=B as one pure function. {@code baseOverride} null = the computed base. An override that differs from the
     * computed base needs a non-blank reason (1607); the recorded base is never negative (1200). The reason is kept only when
     * the base really differs.
     */
    static PaymentFigures computeFigures(BigDecimal computedBase, BigDecimal baseOverride, String overrideReason,
                                         BigDecimal bonus, BillingCurrency payoutCurrency, BigDecimal vndPerUnit) {
        BigDecimal base = baseOverride != null ? baseOverride : computedBase;
        boolean overridden = base.compareTo(computedBase) != 0;
        String reason = overrideReason != null ? overrideReason.trim() : null;
        if (overridden && (reason == null || reason.isEmpty())) {
            throw new AppException(ErrorCode.PAYROLL_BASE_OVERRIDE_NEEDS_REASON);
        }
        if (base.signum() < 0) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }
        BigDecimal total = base.add(bonus);
        BigDecimal rate = payoutCurrency == BillingCurrency.VND ? BigDecimal.ONE : vndPerUnit;
        BigDecimal payout = PayoutMoney.fromVnd(total, payoutCurrency, rate);
        return new PaymentFigures(computedBase, base, overridden ? reason : null, bonus, total, payoutCurrency, rate, payout);
    }

    @Override
    @Transactional
    public PayrollResponse recordPayment(String callerUserId, String workspaceId, String periodId,
                                         RecordPayrollPaymentRequest request) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String userId = request.getUserId() != null ? request.getUserId().trim() : "";
        if (userId.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (request.getBaseOverride() != null && request.getBaseOverride().signum() < 0) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }

        // Lock first, then read: Lock/Unlock/Close/another payment of this period wait here, and the period read below is the
        // committed state (an Unlock that removed the snapshot cannot slip between the check and the write).
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (!period.getStatus().isLockedOrClosed()) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED);
        }

        List<PayrollPeriodItem> items = payrollPeriodItemRepository
                .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, periodId, userId);
        Optional<MonthlyBonus> bonusRow = monthlyBonusRepository.findByPayrollPeriodIdAndUserId(periodId, userId)
                .filter(b -> workspaceId.equals(b.getWorkspaceId()));
        Optional<Payroll> paid = payrollRepository.findFirstByPayrollPeriodIdAndUserIdAndStatus(periodId, userId,
                Payroll.STATUS_PAID);
        // H2: the recipient is whoever the snapshot pays, member or not — but someone the snapshot does not know (no item, no
        // bonus) has nothing to be paid in this period. A legacy PAID row (empty legacy snapshot) still answers as a retry/1594.
        if (items.isEmpty() && bonusRow.isEmpty() && paid.isEmpty()) {
            throw new AppException(ErrorCode.PAYROLL_NO_COMPLETED_TASKS);
        }

        BigDecimal computedBase = items.stream().map(PayrollPeriodItem::getValueVnd).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal bonus = bonusRow.map(MonthlyBonus::getBonusAmount).orElse(BigDecimal.ZERO);
        BillingCurrency currency = payoutCurrencyRepository.findByWorkspaceIdAndUserId(workspaceId, userId)
                .map(choice -> PayoutMoney.currencyOf(choice.getCurrency()))
                .orElse(BillingCurrency.VND);
        BigDecimal vndPerUnit = currency == BillingCurrency.VND ? BigDecimal.ONE : fxRateService.current().vnd(currency);
        PaymentFigures figures = computeFigures(computedBase, request.getBaseOverride(), request.getOverrideReason(), bonus,
                currency, vndPerUnit);

        // VQ-04 — a PAID row is immutable here. The same figures again (double click, replayed request, two tabs) are a retry:
        // the stored row back, nothing written, no second audit row, paidAt and the stored payout kept (the rate may have moved
        // since). Different figures are a correction, which is Revert then Record.
        if (paid.isPresent()) {
            if (sameRecordedPayment(paid.get(), figures)) {
                return PayrollResponse.fromEntity(paid.get(), period.getName());
            }
            throw new AppException(ErrorCode.PAYROLL_ALREADY_PAID);
        }

        // A legacy UNPAID row (written by the pre-period code, never a payment) is upgraded instead of left beside the payment.
        Payroll payroll = payrollRepository
                .findByWorkspaceIdAndPayrollPeriodIdAndUserIdOrderByCreatedAtDesc(workspaceId, periodId, userId).stream()
                .filter(row -> Payroll.STATUS_UNPAID.equals(row.getStatus()))
                .findFirst()
                .orElseGet(() -> Payroll.builder()
                        .userId(userId)
                        .payrollPeriodId(periodId)
                        .workspaceId(workspaceId)
                        .profileId(workspace.getProfileId())
                        .month(period.getLegacyMonth())
                        .year(period.getLegacyYear())
                        .build());
        LocalDateTime now = LocalDateTime.now(clock);
        payroll.setComputedBase(figures.computedBase());
        payroll.setBaseSalary(figures.base());
        payroll.setBaseOverrideReason(figures.overrideReason());
        payroll.setBonus(figures.bonus());
        payroll.setTotalAmount(figures.total());
        payroll.setPayoutCurrency(figures.payoutCurrency().name());
        payroll.setPayoutAmount(figures.payoutAmount());
        payroll.setPayoutRate(figures.payoutRate());
        payroll.setStatus(Payroll.STATUS_PAID);
        payroll.setPaidAt(now);
        try {
            payroll = payrollRepository.saveAndFlush(payroll);
        } catch (DataIntegrityViolationException e) {
            // Backstop of the advisory lock: "Payroll_payrollPeriodId_userId_paid_key" — someone else's PAID row won.
            throw new AppException(ErrorCode.PAYROLL_ALREADY_PAID);
        }

        // P7 F1 (a): best-effort — the PAID row with paidAt is its own trace. Works only because record() is REQUIRES_NEW.
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.payment_confirmed", "Payroll", payroll.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.payment.audit_write_failed action=confirmed", e);
        }
        return PayrollResponse.fromEntity(payroll, period.getName());
    }

    @Override
    @Transactional
    public PayrollResponse revertPayment(String callerUserId, String workspaceId, String periodId, String targetUserId,
                                         String reason) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String why = reason != null ? reason.trim() : "";
        if (why.isEmpty()) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);

        Payroll payroll = payrollRepository
                .findFirstByPayrollPeriodIdAndUserIdAndStatus(periodId, targetUserId, Payroll.STATUS_PAID)
                .filter(row -> workspaceId.equals(row.getWorkspaceId()))
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND));

        payroll.setStatus(Payroll.STATUS_REVERTED);
        payroll.setRevertedAt(LocalDateTime.now(clock));
        payroll.setRevertedById(callerUserId);
        payroll.setRevertReason(why);
        payroll = payrollRepository.saveAndFlush(payroll);

        // P7 F1 (a): best-effort since Q5=A — the row stays, REVERTED with revertedAt/By/reason, so it tells its own story
        // (the old revert deleted the row and therefore had to fail with its audit).
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.payment_reverted", "Payroll", payroll.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.payment.audit_write_failed action=reverted", e);
        }
        return PayrollResponse.fromEntity(payroll, period.getName());
    }

    @Override
    @Transactional
    public PayoutCurrencyResponse setPayoutCurrency(String callerUserId, String workspaceId, String targetUserId,
                                                    String currency) {
        // Same guards, in the same order, as the payments: it changes what a member is paid in.
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);

        BillingCurrency chosen = BillingCurrency.of(currency)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_CURRENCY_UNSUPPORTED));
        if (!workspaceMemberRepository.existsByUserIdAndWorkspaceId(targetUserId, workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        }

        // No period check: a recorded payment keeps the currency and rate it was paid at; only unpaid figures follow.
        PayoutCurrency choice = payoutCurrencyRepository.findByWorkspaceIdAndUserId(workspaceId, targetUserId)
                .orElseGet(() -> PayoutCurrency.builder().workspaceId(workspaceId).userId(targetUserId).build());
        choice.setCurrency(chosen.name());
        choice = payoutCurrencyRepository.save(choice);

        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.payout_currency_changed", "PayoutCurrency", choice.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.payout_currency.audit_write_failed", e);
        }

        return PayoutCurrencyResponse.builder().userId(targetUserId).currency(chosen.name()).build();
    }

    /**
     * VQ-04 — whether {@code figures} are the payment {@code paid} already records: base, bonus and total (compareTo — the
     * columns are numeric(65,30)) and the payout currency. Not the payout amount: it was converted at the rate of its own day.
     */
    static boolean sameRecordedPayment(Payroll paid, PaymentFigures figures) {
        return same(paid.getBaseSalary(), figures.base())
                && same(paid.getBonus(), figures.bonus())
                && same(paid.getTotalAmount(), figures.total())
                && PayoutMoney.currencyOf(paid.getPayoutCurrency()) == figures.payoutCurrency();
    }
}
