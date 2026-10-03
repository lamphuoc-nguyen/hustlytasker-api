package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.util.PayoutMoney;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Cluster 3 (msg#30-40, confirm) + Cluster 4 (msg#41-47, revert).
 *
 * <p><b>Divergence from the diagram (2026-09-14):</b> msg#36/#44 blocked BOTH writes while the cycle was locked,
 * but bonuses only exist in a locked cycle and unlocking deletes them — a calculated bonus could never be paid.
 * The rule is now "lock the cycle, then pay": confirm requires the cycle LOCKED and the bonus to equal the
 * calculated {@code MonthlyBonus} (that check, not the lock, is what stops an inflated bonus); revert is allowed
 * in either state; {@code PayrollBonusServiceImpl} refuses to recalculate or unlock while payments exist.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollPaymentServiceImpl implements PayrollPaymentService {

    private final WorkspaceAccessService workspaceAccessService;
    private final PayrollCycleResolver payrollCycleResolver;
    private final PayrollRepository payrollRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final FxRateService fxRateService;

    @Override
    @Transactional
    public PayrollResponse confirm(String callerUserId, String workspaceId, ConfirmPaymentRequest request) {
        // msg#32-34
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#35
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): ĐỌC bảng lương vốn đòi Profile ADMIN (PayrollQueryServiceImpl) mà GHI chỉ đòi Workspace ADMIN —
        // một ADMIN workspace tự đánh dấu dòng lương của mình PAID. Nay ghi cùng trục với đọc. Đứng sau guard workspace (chống dò id).
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): trước bản vá chỉ calculate có gate — xác nhận/hoàn thanh toán lương là đường GHI
        // của tính năng PAYROLL_FULL, cùng khuôn PayrollBonusServiceImpl.calculate (khoá ghi rồi tới gate tính năng).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // Same advisory lock as calculate/revert bonus: the lock state and the bonus read below can't change under
        // this write (e.g. a bonus revert unlocking the cycle mid-payment).
        payrollLockRepository.acquireAdvisoryLock(PayrollCycleResolver.advisoryLockKey(workspaceId, cycle));
        // Payments are recorded against the cycle's final figures, so bonuses must be calculated (cycle locked)
        // first. Replaces msg#36's "must be unlocked", which made a calculated bonus unpayable.
        requireCycleLocked(cycle, workspaceId);

        // msg#37 — D4 cross-field money check (the bonus amount itself is checked against MonthlyBonus below).
        if (request.getTotalAmount().compareTo(request.getBaseSalary().add(request.getBonus())) != 0) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }

        // AF B2 (OPEN_ITEMS N46 (3)): người nhận phải là thành viên workspace — trước bản vá một userId bất kỳ ghi được dòng PAID.
        if (!workspaceMemberRepository.existsByUserIdAndWorkspaceId(request.getUserId(), workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        }

        // The bonus isn't the caller's to choose: exactly this cycle's calculated MonthlyBonus, or 0 for an editor
        // outside the top-N. compareTo, not equals — "20.00" and "20" are the same amount.
        BigDecimal calculatedBonus = monthlyBonusRepository
                .findByUserIdAndWorkspaceIdAndMonthAndYear(request.getUserId(), workspaceId, cycle.month(), cycle.year())
                .map(MonthlyBonus::getBonusAmount)
                .orElse(BigDecimal.ZERO);
        if (request.getBonus().compareTo(calculatedBonus) != 0) {
            throw new AppException(ErrorCode.PAYROLL_BONUS_MISMATCH);
        }

        // V65 — what is actually paid. The three figures above stay dong; the payout is the member's currency (the
        // request's, else their chosen one, else dong), the amount in it, and today's VND per unit of it.
        String requestedCurrency = request.getPayoutCurrency();
        BillingCurrency payoutCurrency = requestedCurrency != null && !requestedCurrency.isBlank()
                ? BillingCurrency.of(requestedCurrency)
                        .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_CURRENCY_UNSUPPORTED))
                : payoutCurrencyRepository.findByWorkspaceIdAndUserId(workspaceId, request.getUserId())
                        .map(choice -> PayoutMoney.currencyOf(choice.getCurrency()))
                        .orElse(BillingCurrency.VND);
        BigDecimal payoutRate = payoutCurrency == BillingCurrency.VND
                ? BigDecimal.ONE
                : fxRateService.current().vnd(payoutCurrency);
        BigDecimal payoutAmount = request.getPayoutAmount() != null
                ? request.getPayoutAmount()
                : payoutCurrency == BillingCurrency.VND
                        ? request.getTotalAmount()
                        : PayoutMoney.fromVnd(request.getTotalAmount(), payoutCurrency, payoutRate);
        // Paid in dong, the payout is the dong total itself; elsewhere it can't carry more places than the currency has.
        if (payoutCurrency == BillingCurrency.VND
                ? payoutAmount.compareTo(request.getTotalAmount()) != 0
                : payoutAmount.stripTrailingZeros().scale() > 2) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }

        // msg#38 — upsert by unique key (userId, month, year, workspaceId).
        LocalDateTime now = LocalDateTime.now(clock);
        Payroll payroll = payrollRepository
                .findByUserIdAndMonthAndYearAndWorkspaceId(request.getUserId(), cycle.month(), cycle.year(), workspaceId)
                .orElseGet(() -> Payroll.builder()
                        .userId(request.getUserId())
                        .month(cycle.month())
                        .year(cycle.year())
                        .workspaceId(workspaceId)
                        .profileId(workspace.getProfileId())
                        .build());
        payroll.setBaseSalary(request.getBaseSalary());
        payroll.setBonus(request.getBonus());
        payroll.setTotalAmount(request.getTotalAmount());
        payroll.setPayoutCurrency(payoutCurrency.name());
        payroll.setPayoutAmount(payoutAmount);
        payroll.setPayoutRate(payoutRate);
        payroll.setStatus(Payroll.STATUS_PAID);
        payroll.setPaidAt(now);
        payroll = payrollRepository.save(payroll);

        // msg#39 — renamed away from the diagram's "payroll.locked" (D3 sub-finding: this doesn't touch
        // PayrollLock at all).
        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
            "payroll.payment_confirmed", "Payroll", payroll.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.payment.audit_write_failed action=confirmed", e);
        }

        // msg#40
        return PayrollResponse.fromEntity(payroll);
    }

    @Override
    @Transactional
    public void revert(String callerUserId, String workspaceId, String targetUserId) {
        // msg#41-42 — signature takes only (userId, workspaceId); cycle is NEVER taken from the client.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#43 — "PayrollLock của cycle THẬT", resolved from the workspace, not a client-supplied month/year.
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // AF B2 (OPEN_ITEMS N46 (a)): cùng luật confirm — hoàn thanh toán là ghi bảng lương, đòi Profile ADMIN.
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        // AF A2.2 (OPEN_ITEMS N44 (2)(3)): trước bản vá chỉ calculate có gate — xác nhận/hoàn thanh toán lương là đường GHI
        // của tính năng PAYROLL_FULL, cùng khuôn PayrollBonusServiceImpl.calculate (khoá ghi rồi tới gate tính năng).
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#44's lock check is gone: revert is a correction, allowed locked or not. Inflating a bonus through
        // revert + re-confirm is blocked by confirm's MonthlyBonus check instead.

        // msg#45
        Payroll payroll = payrollRepository
                .findByUserIdAndMonthAndYearAndWorkspaceId(targetUserId, cycle.month(), cycle.year(), workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND));

        // msg#46 — hard delete, absence = UNPAID (state diagram §4).
        String payrollId = payroll.getId();
        payrollRepository.delete(payroll);

        // msg#46 audit — renamed away from the diagram's "payroll.unlocked" (same D3 sub-finding as confirm).
        // P7 F1 — TRẦN, không bọc. Luật ở javadoc AuditLogService, cả hai vế đúng ở đây:
        // (a) msg#46 xoá CỨNG hàng Payroll và "vắng mặt = UNPAID" (state diagram §4), nên nếu dòng audit
        //     mất thì không còn gì trong dữ liệu phân biệt "chưa từng trả" với "đã trả rồi huỷ" — khác
        //     confirm() ngay trên, nơi hàng Payroll ở lại với status PAID + paidAt và tự kể chuyện.
        // (b) method này CÓ @Transactional, nên ném thật sự rollback được lệnh delete vừa chạy.
        // Đổi từ best-effort sang trần ngày 2026-09-03 khi luật được viết ra; xem HISTORY §13.16.
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.payment_reverted", "Payroll", payrollId);
    }

    @Override
    @Transactional
    public PayoutCurrencyResponse setPayoutCurrency(String callerUserId, String workspaceId, String targetUserId,
                                                    String currency) {
        // Same guards, in the same order, as confirm/revert: it changes what a member is paid in.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        profileAccessService.verifyAccess(callerUserId, workspace.getProfileId(), ProfileRole.ADMIN);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "PAYROLL_FULL");

        BillingCurrency chosen = BillingCurrency.of(currency)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_CURRENCY_UNSUPPORTED));
        if (!workspaceMemberRepository.existsByUserIdAndWorkspaceId(targetUserId, workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        }

        // No lock check: a recorded payment keeps the currency and rate it was paid at; only unpaid figures follow.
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

    private void requireCycleLocked(PayrollCycleResolver.Cycle cycle, String workspaceId) {
        boolean locked = payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .map(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .orElse(false);
        if (!locked) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED);
        }
    }
}
