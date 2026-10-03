package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollLockStatusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollQueryService;
import xyz.hustlytasker.payroll.util.PayoutMoney;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;
import xyz.hustlytasker.billing.service.EntitlementsService;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Cluster 1 (msg#1-7). Composed read — one call instead of the diagram's four separate round-trips
 * (users, tasks, bonuses, payrolls), same rationale as F09's {@code PortalSnapshotService}.
 */
@Service
@RequiredArgsConstructor
public class PayrollQueryServiceImpl implements PayrollQueryService {

    private final PayrollCycleResolver payrollCycleResolver;
    private final ProfileAccessService profileAccessService;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;
    private final TaskRepository taskRepository;
    private final ErrorLogRepository errorLogRepository;
    private final MonthlyRankRepository monthlyRankRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollRepository payrollRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final EntitlementsService entitlementsService;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final FxRateService fxRateService;

    @Override
    public PayrollDataResponse getPayrollData(String callerUserId, String workspaceId) {
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        // msg#2: verifyProfileAdminAccess — DUY NHẤT guard cấp profile của F13 (D9), không phải workspace.
        //
        // ⚠️ IDOR fix, found writing Giai đoạn D's PayrollIdorIntegrationTest: resolveProfileId (throws
        // PAYROLL_PROFILE_UNRESOLVED) and profileAccessService.verifyAccess (throws PROFILE_ACCESS_DENIED)
        // used to propagate their own distinct ErrorCodes past this point. For a caller with ZERO
        // relationship to workspaceId, that let a foreign-but-real workspace ("exists, I'm just not its
        // profile's admin" -> 1102) be told apart from a random UUID ("doesn't exist" -> 1103) — exactly
        // the oracle WorkspaceAccessService's own javadoc says the generic WORKSPACE_ACCESS_DENIED exists
        // to prevent, and the same class of bug TaskServiceImpl.createTask's "Security fix: verify first"
        // comment already fixed once elsewhere in this codebase. Both failures are normalized to the one
        // generic code here. Every other F13 cluster gets this property for free because they call
        // workspaceAccessService.verifyAccess(...) FIRST, before loading anything workspace-specific —
        // cluster 1 can't do that (the guard is profile-scoped, and the profileId to check only exists
        // on the workspace row, D9), so the normalization has to happen after the fact instead.
        String profileId;
        try {
            profileId = payrollCycleResolver.resolveProfileId(workspace);
            // AF A3: IgnoringLock trong vòng try (mọi lỗi ở đây bị đổi thành WORKSPACE_ACCESS_DENIED) — khoá LOCKED do
            // requireFeature ngay dưới trả về đúng 1271.
            profileAccessService.verifyAccessIgnoringLock(callerUserId, profileId, ProfileRole.ADMIN);
        } catch (AppException e) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        // AF A2.2 (OPEN_ITEMS N44 (2)): bảng lương là màn của PAYROLL_FULL — đứng NGOÀI try/catch ở trên để mã BILLING_*
        // không bị đổi thành WORKSPACE_ACCESS_DENIED; đọc ⇒ chỉ gate tính năng (GRACE vẫn xem được — D6).
        entitlementsService.requireFeature(profileId, "PAYROLL_FULL");

        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        List<WorkspaceMember> members = workspaceMemberRepository.findByWorkspaceId(workspaceId);
        Map<String, User> usersById = userRepository.findAllById(
                        members.stream().map(WorkspaceMember::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, u -> u));

        Map<String, BigDecimal> completedRevenue = toRevenueMap(
                taskRepository.sumValueByAssigneeIdForStatuses(workspaceId, TaskStatusCatalog.SALARY_COMPLETED));
        // Spec v2 §4/R10 (Q4): lương chờ = cột "Lương chờ" — Quá hạn KHÔNG tính (thay D2 cũ), Hoàn tất đã là completed.
        Map<String, BigDecimal> pendingRevenue = toRevenueMap(
                taskRepository.sumValueByAssigneeIdForStatuses(workspaceId, TaskStatusCatalog.PENDING_PAY));
        Map<String, Integer> penalties = errorLogRepository.sumCalculatedScoreByUserIdForWorkspace(workspaceId)
                .stream().collect(Collectors.toMap(ErrorLogRepository.UserPenaltyProjection::getUserId,
                        ErrorLogRepository.UserPenaltyProjection::getTotalPenalty));
        Map<String, MonthlyRank> ranks = monthlyRankRepository
                .findByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year())
                .stream().collect(Collectors.toMap(MonthlyRank::getUserId, r -> r));
        Map<String, MonthlyBonus> bonuses = monthlyBonusRepository
                .findByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year())
                .stream().collect(Collectors.toMap(MonthlyBonus::getUserId, b -> b));
        Map<String, Payroll> payrolls = payrollRepository
                .findByWorkspaceIdAndMonthAndYear(workspaceId, cycle.month(), cycle.year())
                .stream().collect(Collectors.toMap(Payroll::getUserId, p -> p));

        // V65 — each member's figures again in their payout currency (no row = dong).
        FxRates rates = fxRateService.current();
        Map<String, String> payoutCurrencies = payoutCurrencyRepository.findByWorkspaceId(workspaceId).stream()
                .collect(Collectors.toMap(PayoutCurrency::getUserId, PayoutCurrency::getCurrency));
        Map<String, List<TaskRepository.AssigneePayByCurrencyProjection>> completedPay = taskRepository
                .sumPayByAssigneeIdAndCurrencyForStatuses(workspaceId, TaskStatusCatalog.SALARY_COMPLETED).stream()
                .collect(Collectors.groupingBy(TaskRepository.AssigneePayByCurrencyProjection::getAssigneeId));
        Map<String, List<TaskRepository.AssigneePayByCurrencyProjection>> pendingPay = taskRepository
                .sumPayByAssigneeIdAndCurrencyForStatuses(workspaceId, TaskStatusCatalog.PENDING_PAY).stream()
                .collect(Collectors.groupingBy(TaskRepository.AssigneePayByCurrencyProjection::getAssigneeId));

        PayrollLockStatusResponse lockStatus = payrollLockRepository
                .findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .map(PayrollLockStatusResponse::fromEntity)
                .orElseGet(() -> PayrollLockStatusResponse.unlocked(cycle.month(), cycle.year()));

        List<PayrollDataResponse.EditorRow> rows = members.stream()
                .map(member -> {
                    String userId = member.getUserId();
                    User user = usersById.get(userId);
                    Payroll payroll = payrolls.get(userId);
                    MonthlyBonus bonus = bonuses.get(userId);
                    MonthlyRank rank = ranks.get(userId);
                    BillingCurrency currency = PayoutMoney.currencyOf(payoutCurrencies.get(userId));
                    BigDecimal rate = rates.vnd(currency);
                    return PayrollDataResponse.EditorRow.builder()
                            .userId(userId)
                            .username(user != null ? user.getUsername() : null)
                            .nickname(user != null ? user.getNickname() : null)
                            .completedRevenue(completedRevenue.getOrDefault(userId, BigDecimal.ZERO))
                            .pendingRevenue(pendingRevenue.getOrDefault(userId, BigDecimal.ZERO))
                            .totalPenalty(penalties.getOrDefault(userId, 0))
                            .rank(rank != null ? rank.getRank() : null)
                            .bonus(bonus != null ? MonthlyBonusResponse.fromEntity(bonus) : null)
                            .paidBaseSalary(payroll != null ? payroll.getBaseSalary() : null)
                            .paidBonus(payroll != null ? payroll.getBonus() : null)
                            .paidTotalAmount(payroll != null ? payroll.getTotalAmount() : null)
                            .paymentStatus(payroll != null ? payroll.getStatus() : null)
                            .paidAt(payroll != null ? payroll.getPaidAt() : null)
                            .payoutCurrency(currency.name())
                            .payoutRate(rate)
                            .completedPayout(PayoutMoney.taskPay(completedPay.get(userId), currency, rate))
                            .pendingPayout(PayoutMoney.taskPay(pendingPay.get(userId), currency, rate))
                            .bonusPayout(bonus != null
                                    ? PayoutMoney.fromVnd(bonus.getBonusAmount(), currency, rate) : null)
                            .paidPayoutCurrency(payroll != null ? payroll.getPayoutCurrency() : null)
                            .paidPayoutAmount(payroll != null ? payroll.getPayoutAmount() : null)
                            .paidPayoutRate(payroll != null ? payroll.getPayoutRate() : null)
                            .build();
                })
                .toList();

        return PayrollDataResponse.builder()
                .month(cycle.month())
                .year(cycle.year())
                .lockStatus(lockStatus)
                .editors(rows)
                .ratesAsOf(rates.asOf())
                .ratesLive(rates.live())
                .build();
    }

    @Override
    public List<PayrollResponse> getMyPayrollHistory(String callerUserId) {
        // Only the caller's own rows, keyed by the authenticated id — there's nothing else to authorize. A row
        // normally exists only once a payment is confirmed (absence = UNPAID); the PAID filter guards against
        // any row left in another state.
        return payrollRepository.findByUserIdOrderByYearDescMonthDesc(callerUserId).stream()
                .filter(payroll -> Payroll.STATUS_PAID.equals(payroll.getStatus()))
                .map(PayrollResponse::fromEntity)
                .toList();
    }

    private Map<String, BigDecimal> toRevenueMap(List<TaskRepository.AssigneeRevenueProjection> projections) {
        Map<String, BigDecimal> map = new HashMap<>();
        for (TaskRepository.AssigneeRevenueProjection p : projections) {
            map.put(p.getAssigneeId(), p.getTotalValue());
        }
        return map;
    }
}
