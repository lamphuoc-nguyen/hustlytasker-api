package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.fx.BillingCurrency;
import xyz.hustlytasker.common.fx.FxRateService;
import xyz.hustlytasker.common.fx.FxRates;
import xyz.hustlytasker.payroll.dto.response.MyPayItemsResponse;
import xyz.hustlytasker.payroll.dto.response.MyPendingPayResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollDiscrepanciesResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodDetailResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodItemResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollQueryService;
import xyz.hustlytasker.payroll.util.PayoutMoney;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollCloseRule;
import xyz.hustlytasker.payroll.util.PayrollFolderPaths;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.clean;
import static xyz.hustlytasker.payroll.util.PayrollAmounts.orZero;
import static xyz.hustlytasker.payroll.util.PayrollAmounts.same;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3, §2.6, §4.5) — the Salary page of one period, its "Changes after lock", and
 * the editor's "My pay". Replaces the cycle page ({@code getPayrollData}): nothing here reads {@code PayrollLock} or the
 * workspace's month any more.
 *
 * <p><b>Where the figures come from.</b> OPEN: live — the period's Completed tasks ({@code TaskRepository.findPayrollSnapshotRows},
 * the same set the Lock will snapshot) and its ADJUSTMENT rows; every current member gets a row. LOCKED/CLOSED: the snapshot —
 * TASK/ADJUSTMENT rows and {@code MonthlyBonus} (round A2, owner Q3/Q6: no penalty points, no rank letter, MonthlyRank not read); the
 * recipients are the people in it plus anyone with a payment row, never "the current members" (plan §5 H2). In both, the
 * pending/Quá hạn figures of the period's tasks are live (what is still being worked on).
 *
 * <p>Payout figures follow Q4=B: the dong total converted at today's rate into the editor's payout currency — what Record
 * payment would pay now — not the per-task agreed amounts of V65.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PayrollQueryServiceImpl implements PayrollQueryService {

    /** Spec v2 §4 / Q4: tasks in Quá hạn are left OUT of pending pay and counted apart. */
    static final Set<String> OVERDUE_EXCLUDED = Set.of(TaskStatusCatalog.OVERDUE);
    /** At most this many "Tasks without a period" are listed (the count is exact). */
    static final int TASKS_WITHOUT_PERIOD_LIMIT = 200;

    static final String SOURCE_LIVE = "LIVE";
    static final String SOURCE_SNAPSHOT = "SNAPSHOT";

    static final String PAYMENT_PAID = Payroll.STATUS_PAID;
    static final String PAYMENT_REVERTED = Payroll.STATUS_REVERTED;
    static final String PAYMENT_UNPAID = Payroll.STATUS_UNPAID;

    static final String REASON_PERIOD_OPEN = "PERIOD_OPEN";
    static final String REASON_PAYMENT_REVERTED = "PAYMENT_REVERTED";
    static final String REASON_NOTHING_TO_PAY = "NOTHING_TO_PAY";
    static final String REASON_NEGATIVE_BASE = "NEGATIVE_BASE";
    static final String REASON_CHANGED_AFTER_LOCK = "CHANGED_AFTER_LOCK";
    static final String REASON_NOT_A_MEMBER = "NOT_A_MEMBER";

    static final String CHANGE_VALUE = "VALUE_CHANGED";
    static final String CHANGE_NOT_COMPLETED = "NOT_COMPLETED";
    static final String CHANGE_ASSIGNEE = "ASSIGNEE_CHANGED";
    static final String CHANGE_DELETED = "TASK_DELETED";
    static final String CHANGE_PERIOD = "PERIOD_CHANGED";
    /**
     * Round D (review finding): the task matches its snapshot again, but an adjustment made for an earlier change of it still
     * counts in an open (or later) period — e.g. reopened after Close, made up with a deduction, then completed again.
     */
    static final String CHANGE_UNDONE = "CHANGE_UNDONE";

    private final PayrollAccessGuard accessGuard;
    private final EntitlementsService entitlementsService;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final PayrollRepository payrollRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;
    private final FxRateService fxRateService;
    private final PayrollFolderPaths payrollFolderPaths;

    // ------------------------------------------------------------------------------------------------------------ Salary

    @Override
    public PayrollPeriodDetailResponse getPeriodDetail(String callerUserId, String workspaceId, String periodId) {
        accessGuard.requirePayrollReader(callerUserId, workspaceId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        boolean snapshot = period.getStatus().isLockedOrClosed();

        Set<String> members = workspaceMemberRepository.findByWorkspaceId(workspaceId).stream()
                .map(WorkspaceMember::getUserId).collect(Collectors.toSet());
        Map<String, EditorAcc> editors = new LinkedHashMap<>();
        boolean reconstructed = false;
        Set<String> changedAfterLock = Set.of();
        int discrepancyCount = 0;

        if (snapshot) {
            List<PayrollPeriodItem> items = payrollPeriodItemRepository
                    .findByWorkspaceIdAndPayrollPeriodIdOrderByAssigneeIdAscCreatedAtAscIdAsc(workspaceId, periodId);
            List<PayrollPeriodItem> taskItems = new ArrayList<>();
            for (PayrollPeriodItem item : items) {
                EditorAcc acc = acc(editors, item.getAssigneeId());
                if (acc == null) {
                    continue;
                }
                if (item.getKind() == PayrollPeriodItemKind.TASK) {
                    taskItems.add(item);
                    acc.addTask(item.getValueVnd(), new BreakdownKey(item.getClientId(), item.getProjectFolderId(),
                            item.getBrandName(), item.getProjectName(), item.getProjectFolderName()));
                    reconstructed |= Boolean.TRUE.equals(item.getReconstructed());
                } else {
                    acc.addAdjustment(item);
                }
            }
            for (MonthlyBonus bonus : monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(workspaceId,
                    periodId)) {
                EditorAcc acc = acc(editors, bonus.getUserId());
                if (acc != null) {
                    acc.bonus = bonus;
                }
            }
            List<Change> changes = changesAfterLock(workspaceId, taskItems, madeUpItemIds(workspaceId, periodId));
            discrepancyCount = changes.size();
            changedAfterLock = changes.stream().map(change -> change.item().getAssigneeId()).collect(Collectors.toSet());
        } else {
            List<TaskRepository.PayrollSnapshotRow> rows = taskRepository.findPayrollSnapshotRows(workspaceId, periodId,
                    TaskStatusCatalog.SALARY_COMPLETED);
            PayrollFolderPaths.Resolver paths = payrollFolderPaths.forTasks(workspaceId,
                    rows.stream().map(TaskRepository.PayrollSnapshotRow::getClientId).toList(),
                    rows.stream().map(TaskRepository.PayrollSnapshotRow::getProjectFolderId).toList());
            for (TaskRepository.PayrollSnapshotRow row : rows) {
                EditorAcc acc = acc(editors, row.getAssigneeId());
                if (acc != null) {
                    PayrollFolderPaths.Path path = paths.of(row.getClientId(), row.getProjectFolderId());
                    acc.addTask(row.getValue(), new BreakdownKey(path.clientId(), path.projectFolderId(), path.brandName(),
                            path.projectName(), path.projectFolderName()));
                }
            }
            for (PayrollPeriodItem adjustment : payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(
                    workspaceId, periodId, PayrollPeriodItemKind.ADJUSTMENT)) {
                EditorAcc acc = acc(editors, adjustment.getAssigneeId());
                if (acc != null) {
                    acc.addAdjustment(adjustment);
                }
            }
            members.stream().sorted().forEach(userId -> acc(editors, userId));
        }

        // Live in every status: what of the period is still being worked on (an OPEN period lists those editors too).
        for (TaskRepository.AssigneeRevenueProjection pending : taskRepository.sumValueByAssigneeIdForStatusesInPeriod(
                workspaceId, periodId, TaskStatusCatalog.PENDING_PAY)) {
            EditorAcc acc = snapshot ? editors.get(pending.getAssigneeId()) : acc(editors, pending.getAssigneeId());
            if (acc != null) {
                acc.pendingCount = countOf(pending);
                acc.pendingRevenue = revenueOf(pending);
            }
        }
        for (TaskRepository.AssigneeRevenueProjection overdue : taskRepository.sumValueByAssigneeIdForStatusesInPeriod(
                workspaceId, periodId, OVERDUE_EXCLUDED)) {
            EditorAcc acc = snapshot ? editors.get(overdue.getAssigneeId()) : acc(editors, overdue.getAssigneeId());
            if (acc != null) {
                acc.overdueCount = countOf(overdue);
                acc.overdueRevenue = revenueOf(overdue);
            }
        }

        // Payments: whoever has a PAID/REVERTED row of the period is listed (e.g. a legacy payment of an empty legacy snapshot).
        Map<String, List<Payroll>> paymentsByUser = new LinkedHashMap<>();
        for (Payroll row : payrollRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(workspaceId,
                periodId)) {
            if (PAYMENT_UNPAID.equals(row.getStatus())) {
                continue;
            }
            paymentsByUser.computeIfAbsent(row.getUserId(), k -> new ArrayList<>()).add(row);
            acc(editors, row.getUserId());
        }

        Map<String, String> payoutChoices = payoutCurrencyRepository.findByWorkspaceId(workspaceId).stream()
                .collect(Collectors.toMap(PayoutCurrency::getUserId, PayoutCurrency::getCurrency, (a, b) -> a));
        FxRates rates = fxRateService.current();

        long tasksWithoutPeriodCount = taskRepository.countByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalse(workspaceId);
        List<Task> withoutPeriod = tasksWithoutPeriodCount == 0 ? List.of() : taskRepository
                .findByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalseOrderByCreatedAtDescIdDesc(workspaceId).stream()
                .sorted(Comparator.comparing((Task t) -> !TaskStatusCatalog.SALARY_COMPLETED.contains(t.getStatus())))
                .limit(TASKS_WITHOUT_PERIOD_LIMIT)
                .toList();

        Set<String> userIds = new HashSet<>(editors.keySet());
        withoutPeriod.stream().map(Task::getAssigneeId).filter(Objects::nonNull).forEach(userIds::add);
        Map<String, User> users = usersById(userIds);

        List<PayrollPeriodDetailResponse.EditorRow> rows = new ArrayList<>();
        for (EditorAcc acc : editors.values()) {
            rows.add(editorRow(acc, snapshot, members, changedAfterLock, paymentsByUser.getOrDefault(acc.userId, List.of()),
                    users.get(acc.userId), payoutChoices.get(acc.userId), rates, period.getName()));
        }
        rows.sort(Comparator.comparing(PayrollPeriodDetailResponse.EditorRow::getTotal, Comparator.reverseOrder())
                .thenComparing(row -> displayName(row.getNickname(), row.getUsername()), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(PayrollPeriodDetailResponse.EditorRow::getUserId));

        return PayrollPeriodDetailResponse.builder()
                .period(periodInfo(period))
                .source(snapshot ? SOURCE_SNAPSHOT : SOURCE_LIVE)
                .reconstructed(reconstructed)
                // Exactly the set Close must move (PayrollCloseRule): not cancelled, not paid by the snapshot.
                .unfinishedTaskCount(PayrollCloseRule.unfinishedCount(payrollPeriodItemRepository, workspaceId, periodId))
                .discrepancyCount(discrepancyCount)
                .totals(totals(rows))
                .editors(rows)
                .tasksWithoutPeriodCount(tasksWithoutPeriodCount)
                .tasksWithoutPeriod(withoutPeriod.stream().map(task -> taskWithoutPeriod(task, users)).toList())
                .ratesAsOf(rates.asOf())
                .ratesLive(rates.live())
                .build();
    }

    /** The ids of this period's snapshot items that an adjustment (of any period) was made against. */
    private Set<String> madeUpItemIds(String workspaceId, String periodId) {
        return payrollPeriodItemRepository.findAdjustmentsAgainstPeriod(workspaceId, periodId).stream()
                .map(PayrollPeriodItem::getSourceItemId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private PayrollPeriodDetailResponse.EditorRow editorRow(EditorAcc acc, boolean snapshot, Set<String> members,
                                                            Set<String> changedAfterLock, List<Payroll> payments, User user,
                                                            String payoutChoice, FxRates rates, String periodName) {
        BigDecimal base = acc.taskTotal.add(acc.adjustmentTotal);
        BigDecimal bonusAmount = acc.bonus != null ? orZero(acc.bonus.getBonusAmount()) : BigDecimal.ZERO;
        BigDecimal total = base.add(bonusAmount);
        Payroll paid = payments.stream().filter(p -> PAYMENT_PAID.equals(p.getStatus())).findFirst().orElse(null);
        String paymentStatus = paid != null ? PAYMENT_PAID : payments.isEmpty() ? PAYMENT_UNPAID : PAYMENT_REVERTED;
        BillingCurrency currency = PayoutMoney.currencyOf(payoutChoice);
        BigDecimal rate = currency == BillingCurrency.VND ? BigDecimal.ONE : rates.vnd(currency);
        boolean member = members.contains(acc.userId);

        List<String> unpaidReasons = new ArrayList<>();
        if (paid == null) {
            if (!snapshot) {
                unpaidReasons.add(REASON_PERIOD_OPEN);
            }
            if (PAYMENT_REVERTED.equals(paymentStatus)) {
                unpaidReasons.add(REASON_PAYMENT_REVERTED);
            }
            // Round A2 (Q3): no penalty-only editor any more — only a person listed for a payment row (legacy) with nothing in
            // the snapshot gets here (Record payment would be 1199).
            if (snapshot && acc.taskCount == 0 && acc.adjustments.isEmpty() && acc.bonus == null) {
                unpaidReasons.add(REASON_NOTHING_TO_PAY);
            }
            if (base.signum() < 0) {
                unpaidReasons.add(REASON_NEGATIVE_BASE);
            }
            if (changedAfterLock.contains(acc.userId)) {
                unpaidReasons.add(REASON_CHANGED_AFTER_LOCK);
            }
            if (!member) {
                unpaidReasons.add(REASON_NOT_A_MEMBER);
            }
        }

        List<PayrollPeriodDetailResponse.BreakdownRow> breakdown = acc.breakdown.entrySet().stream()
                .map(entry -> PayrollPeriodDetailResponse.BreakdownRow.builder()
                        .brandName(entry.getKey().brandName())
                        .projectName(entry.getKey().projectName())
                        .projectFolderId(entry.getKey().projectFolderId())
                        .projectFolderName(entry.getKey().projectFolderName())
                        .clientId(entry.getKey().clientId())
                        .taskCount(entry.getValue().taskCount)
                        .totalVnd(clean(entry.getValue().total))
                        .build())
                .sorted(Comparator.comparing(PayrollPeriodDetailResponse.BreakdownRow::getTotalVnd, Comparator.reverseOrder())
                        .thenComparing(row -> Objects.toString(row.getBrandName(), ""))
                        .thenComparing(row -> Objects.toString(row.getProjectName(), ""))
                        .thenComparing(row -> Objects.toString(row.getProjectFolderName(), "")))
                .toList();

        return PayrollPeriodDetailResponse.EditorRow.builder()
                .userId(acc.userId)
                .username(user != null ? user.getUsername() : null)
                .nickname(user != null ? user.getNickname() : null)
                .member(member)
                .taskCount(acc.taskCount)
                .completedRevenue(clean(acc.taskTotal))
                .adjustmentTotal(clean(acc.adjustmentTotal))
                .base(clean(base))
                .pendingTaskCount(acc.pendingCount)
                .pendingRevenue(clean(acc.pendingRevenue))
                .overdueExcludedCount(acc.overdueCount)
                .overdueExcludedRevenue(clean(acc.overdueRevenue))
                .bonus(acc.bonus != null ? PayrollPeriodDetailResponse.Bonus.builder()
                        .rank(acc.bonus.getRank())
                        .percent(clean(acc.bonus.getBonusPercent()))
                        .revenue(clean(acc.bonus.getRevenue()))
                        .amount(clean(acc.bonus.getBonusAmount()))
                        .calculatedAt(acc.bonus.getCalculatedAt())
                        .build() : null)
                .bonusAmount(clean(bonusAmount))
                .total(clean(total))
                .payoutCurrency(currency.name())
                .payoutRate(clean(rate))
                .payoutAmount(clean(PayoutMoney.fromVnd(total, currency, rate)))
                .paymentStatus(paymentStatus)
                .payment(paid != null ? PayrollResponse.fromEntity(paid, periodName) : null)
                .legacyPaidBaseDelta(legacyPaidBaseDelta(paid, snapshot, base))
                .payments(payments.stream().map(p -> PayrollResponse.fromEntity(p, periodName)).toList())
                .unpaidReasons(unpaidReasons)
                .breakdown(breakdown)
                .adjustments(acc.adjustments.stream().map(item -> PayrollPeriodItemResponse.fromEntity(item, periodName)).toList())
                .build();
    }

    /**
     * Review fix (ka-final, plan §3.5): a legacy PAID row (no computedBase — recorded before periods existed, its base typed in
     * by the admin) next to a rebuilt snapshot whose base differs — snapshot base − paid base; null when not legacy, not a
     * snapshot, or equal.
     */
    static BigDecimal legacyPaidBaseDelta(Payroll paid, boolean snapshot, BigDecimal base) {
        if (paid == null || !snapshot || paid.getComputedBase() != null || paid.getBaseSalary() == null
                || same(paid.getBaseSalary(), base)) {
            return null;
        }
        return clean(base.subtract(paid.getBaseSalary()));
    }

    private static PayrollPeriodDetailResponse.Totals totals(List<PayrollPeriodDetailResponse.EditorRow> rows) {
        BigDecimal base = BigDecimal.ZERO;
        BigDecimal bonus = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        int paidCount = 0;
        int unpaidCount = 0;
        for (PayrollPeriodDetailResponse.EditorRow row : rows) {
            base = base.add(row.getBase());
            bonus = bonus.add(row.getBonusAmount());
            total = total.add(row.getTotal());
            if (row.getPayment() != null) {
                paid = paid.add(row.getPayment().getTotalAmount());
                paidCount++;
            } else if (row.getTotal().signum() != 0) {
                unpaidCount++;
            }
        }
        return PayrollPeriodDetailResponse.Totals.builder()
                .editorCount(rows.size())
                .base(clean(base))
                .bonus(clean(bonus))
                .total(clean(total))
                .paid(clean(paid))
                .paidCount(paidCount)
                .unpaidCount(unpaidCount)
                .build();
    }

    private static PayrollPeriodDetailResponse.TaskWithoutPeriod taskWithoutPeriod(Task task, Map<String, User> users) {
        User assignee = task.getAssigneeId() != null ? users.get(task.getAssigneeId()) : null;
        return PayrollPeriodDetailResponse.TaskWithoutPeriod.builder()
                .id(task.getId())
                .title(task.getTitle())
                .status(task.getStatus())
                .completed(TaskStatusCatalog.SALARY_COMPLETED.contains(task.getStatus()))
                .assigneeId(task.getAssigneeId())
                .assigneeName(assignee != null ? displayName(assignee.getNickname(), assignee.getUsername()) : null)
                .value(clean(task.getValue()))
                .clientId(task.getClientId())
                .version(task.getVersion())
                .completedAt(task.getCompletedAt())
                .createdAt(task.getCreatedAt())
                .build();
    }

    static PayrollPeriodDetailResponse.PeriodInfo periodInfo(PayrollPeriod period) {
        return PayrollPeriodDetailResponse.PeriodInfo.builder()
                .id(period.getId())
                .workspaceId(period.getWorkspaceId())
                .name(period.getName())
                .status(period.getStatus().name())
                .openedAt(period.getOpenedAt())
                .openedById(period.getOpenedById())
                .lockedAt(period.getLockedAt())
                .lockedById(period.getLockedById())
                .closedAt(period.getClosedAt())
                .closedById(period.getClosedById())
                .legacyMonth(period.getLegacyMonth())
                .legacyYear(period.getLegacyYear())
                .version(period.getVersion())
                .createdAt(period.getCreatedAt())
                .build();
    }

    // ------------------------------------------------------------------------------------------------- Changes after lock

    @Override
    public PayrollDiscrepanciesResponse getDiscrepancies(String callerUserId, String workspaceId, String periodId) {
        accessGuard.requirePayrollReader(callerUserId, workspaceId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        List<PayrollDiscrepanciesResponse.Discrepancy> list = new ArrayList<>();
        if (period.getStatus().isLockedOrClosed()) {
            List<PayrollPeriodItem> taskItems = payrollPeriodItemRepository.findByWorkspaceIdAndPayrollPeriodIdAndKind(
                    workspaceId, periodId, PayrollPeriodItemKind.TASK);
            // Round D (review finding): read the make-ups every time — a made-up change that was undone since (the task is
            // back as snapshotted) is listed too (CHANGE_UNDONE), else its adjustment would be paid with nothing showing it.
            Map<String, PayrollPeriodItem> madeUp = payrollPeriodItemRepository
                    .findAdjustmentsAgainstPeriod(workspaceId, periodId).stream()
                    .filter(a -> a.getSourceItemId() != null)
                    .collect(Collectors.toMap(PayrollPeriodItem::getSourceItemId, Function.identity(), (a, b) -> a));
            List<Change> changes = changesAfterLock(workspaceId, taskItems, madeUp.keySet());
            if (!changes.isEmpty()) {
                Map<String, String> periodNames = new HashMap<>();
                payrollPeriodRepository.findAllById(madeUp.values().stream().map(PayrollPeriodItem::getPayrollPeriodId)
                                .collect(Collectors.toSet()))
                        .forEach(p -> periodNames.put(p.getId(), p.getName()));
                Set<String> userIds = new HashSet<>();
                for (Change change : changes) {
                    userIds.add(change.item().getAssigneeId());
                    if (change.task() != null && change.task().getAssigneeId() != null) {
                        userIds.add(change.task().getAssigneeId());
                    }
                }
                Map<String, User> users = usersById(userIds);
                for (Change change : changes) {
                    PayrollPeriodItem adjustment = madeUp.get(change.item().getId());
                    list.add(discrepancy(change, users, adjustment,
                            adjustment != null ? periodNames.get(adjustment.getPayrollPeriodId()) : null));
                }
                list.sort(Comparator.comparing((PayrollDiscrepanciesResponse.Discrepancy d) ->
                                Objects.toString(d.getAssigneeName(), ""), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(d -> Objects.toString(d.getTitle(), ""), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(PayrollDiscrepanciesResponse.Discrepancy::getItemId));
            }
        }
        return PayrollDiscrepanciesResponse.builder()
                .payrollPeriodId(period.getId())
                .periodName(period.getName())
                .periodStatus(period.getStatus().name())
                .count(list.size())
                .discrepancies(list)
                .build();
    }

    /** One snapshotted task whose live task differs (task null = deleted). */
    record Change(PayrollPeriodItem item, Task task, List<String> kinds) {
    }

    /** {@link #changesAfterLock(String, List, Set)} without make-ups (no {@code CHANGE_UNDONE} row). */
    List<Change> changesAfterLock(String workspaceId, List<PayrollPeriodItem> taskItems) {
        return changesAfterLock(workspaceId, taskItems, Set.of());
    }

    /**
     * Q2=A: compares each TASK row with its live task — deleted, no longer Completed, value changed, assignee changed, moved
     * to another period. Tasks of another workspace never match (a task id is unique, but the check costs nothing). Round D:
     * a row that matches its task again but is in {@code madeUpItemIds} (an adjustment was made against it) is a change too,
     * {@code CHANGE_UNDONE} — the adjustment still counts and nothing else would show it.
     */
    List<Change> changesAfterLock(String workspaceId, List<PayrollPeriodItem> taskItems, Set<String> madeUpItemIds) {
        if (taskItems.isEmpty()) {
            return List.of();
        }
        Map<String, Task> live = new HashMap<>();
        for (Task task : taskRepository.findAllById(taskItems.stream().map(PayrollPeriodItem::getTaskId)
                .filter(Objects::nonNull).collect(Collectors.toSet()))) {
            if (workspaceId.equals(task.getWorkspaceId())) {
                live.put(task.getId(), task);
            }
        }
        List<Change> changes = new ArrayList<>();
        for (PayrollPeriodItem item : taskItems) {
            Task task = item.getTaskId() != null ? live.get(item.getTaskId()) : null;
            List<String> kinds = new ArrayList<>();
            if (task == null) {
                kinds.add(CHANGE_DELETED);
            } else {
                if (!TaskStatusCatalog.SALARY_COMPLETED.contains(task.getStatus())) {
                    kinds.add(CHANGE_NOT_COMPLETED);
                }
                if (!same(task.getValue(), item.getValueVnd())) {
                    kinds.add(CHANGE_VALUE);
                }
                if (!Objects.equals(task.getAssigneeId(), item.getAssigneeId())) {
                    kinds.add(CHANGE_ASSIGNEE);
                }
                if (!Objects.equals(task.getPayrollPeriodId(), item.getPayrollPeriodId())) {
                    kinds.add(CHANGE_PERIOD);
                }
            }
            if (kinds.isEmpty() && madeUpItemIds.contains(item.getId())) {
                kinds.add(CHANGE_UNDONE);
            }
            if (!kinds.isEmpty()) {
                changes.add(new Change(item, task, kinds));
            }
        }
        return changes;
    }

    private static PayrollDiscrepanciesResponse.Discrepancy discrepancy(Change change, Map<String, User> users,
                                                                         PayrollPeriodItem adjustment, String adjustmentPeriodName) {
        PayrollPeriodItem item = change.item();
        Task task = change.task();
        boolean completed = task != null && TaskStatusCatalog.SALARY_COMPLETED.contains(task.getStatus());
        boolean stillCounts = completed && Objects.equals(task.getAssigneeId(), item.getAssigneeId());
        // CHANGE_UNDONE: the task is as snapshotted (live − snapshot = 0), so what is left to settle is the make-up itself.
        BigDecimal delta = change.kinds().contains(CHANGE_UNDONE)
                ? (adjustment != null ? orZero(adjustment.getValueVnd()).negate() : BigDecimal.ZERO)
                : (stillCounts ? orZero(task.getValue()) : BigDecimal.ZERO).subtract(orZero(item.getValueVnd()));
        User snapshotAssignee = users.get(item.getAssigneeId());
        User liveAssignee = task != null && task.getAssigneeId() != null ? users.get(task.getAssigneeId()) : null;
        return PayrollDiscrepanciesResponse.Discrepancy.builder()
                .itemId(item.getId())
                .taskId(item.getTaskId())
                .title(item.getTitle() != null ? item.getTitle() : task != null ? task.getTitle() : null)
                .kinds(change.kinds())
                .assigneeId(item.getAssigneeId())
                .assigneeName(snapshotAssignee != null
                        ? displayName(snapshotAssignee.getNickname(), snapshotAssignee.getUsername()) : null)
                .itemValueVnd(clean(item.getValueVnd()))
                .itemCompletedAt(item.getCompletedAt())
                .brandName(item.getBrandName())
                .projectName(item.getProjectName())
                .projectFolderName(item.getProjectFolderName())
                .reconstructed(item.getReconstructed())
                .taskExists(task != null)
                .liveStatus(task != null ? task.getStatus() : null)
                .liveCompleted(task != null ? completed : null)
                .liveAssigneeId(task != null ? task.getAssigneeId() : null)
                .liveAssigneeName(liveAssignee != null ? displayName(liveAssignee.getNickname(), liveAssignee.getUsername()) : null)
                .liveValue(task != null ? clean(task.getValue()) : null)
                .livePayrollPeriodId(task != null ? task.getPayrollPeriodId() : null)
                .deltaVnd(clean(delta))
                .adjustment(adjustment != null ? PayrollPeriodItemResponse.fromEntity(adjustment, adjustmentPeriodName) : null)
                .build();
    }

    // ------------------------------------------------------------------------------------------------------------ My pay

    @Override
    public List<PayrollResponse> getMyPayrollHistory(String callerUserId) {
        // Only the caller's own rows, keyed by the authenticated id. PAID and REVERTED (Q5=A — the editor sees a payment that
        // was undone); a legacy UNPAID row was never a payment.
        List<Payroll> rows = payrollRepository.findByUserIdOrderByCreatedAtDescIdDesc(callerUserId).stream()
                .filter(row -> PAYMENT_PAID.equals(row.getStatus()) || PAYMENT_REVERTED.equals(row.getStatus()))
                .toList();
        Map<String, String> periodNames = new HashMap<>();
        Set<String> periodIds = rows.stream().map(Payroll::getPayrollPeriodId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (!periodIds.isEmpty()) {
            payrollPeriodRepository.findAllById(periodIds).forEach(p -> periodNames.put(p.getId(), p.getName()));
        }
        return rows.stream()
                .map(row -> PayrollResponse.fromEntity(row, periodNames.get(row.getPayrollPeriodId())))
                .toList();
    }

    @Override
    public MyPendingPayResponse getMyPendingPay(String callerUserId, String workspaceId, String periodId) {
        // Membership first (any role): a stranger and a random id get the same generic 1103 before anything is loaded. No
        // "whose" parameter: the id is the authenticated caller's, so a member only ever reads their own figures.
        Workspace workspace = accessGuard.requireMember(callerUserId, workspaceId);
        entitlementsService.requireFeature(workspace.getProfileId(), PayrollAccessGuard.FEATURE);

        PayrollPeriod period = periodId != null && !periodId.isBlank()
                ? accessGuard.loadPeriod(workspaceId, periodId.trim())
                : payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(workspaceId,
                        EnumSet.of(PayrollPeriodStatus.OPEN)).orElse(null);

        FxRates rates = fxRateService.current();
        BillingCurrency currency = PayoutMoney.currencyOf(payoutCurrencyRepository
                .findByWorkspaceIdAndUserId(workspaceId, callerUserId).map(PayoutCurrency::getCurrency).orElse(null));
        BigDecimal rate = currency == BillingCurrency.VND ? BigDecimal.ONE : rates.vnd(currency);

        MyPendingPayResponse.MyPendingPayResponseBuilder out = MyPendingPayResponse.builder()
                .workspaceId(workspaceId)
                .userId(callerUserId)
                .payoutCurrency(currency.name())
                .payoutRate(clean(rate))
                .ratesAsOf(rates.asOf())
                .ratesLive(rates.live());
        if (period == null) {
            BigDecimal zero = PayoutMoney.round(BigDecimal.ZERO, currency);
            return out.pendingTaskCount(0L).pendingRevenue(BigDecimal.ZERO).pendingPayout(zero)
                    .overdueExcludedCount(0L).overdueExcludedRevenue(BigDecimal.ZERO).overdueExcludedPayout(zero)
                    .approvedTaskCount(0L).approvedRevenue(BigDecimal.ZERO).approvedBonus(BigDecimal.ZERO)
                    .approvedPayout(zero).approvedByBrand(List.of()).paid(false)
                    .build();
        }
        String pid = period.getId();

        TaskRepository.AssigneeRevenueProjection pending = callersRow(
                taskRepository.sumValueByAssigneeIdForStatusesInPeriod(workspaceId, pid, TaskStatusCatalog.PENDING_PAY),
                callerUserId);
        TaskRepository.AssigneeRevenueProjection overdue = callersRow(
                taskRepository.sumValueByAssigneeIdForStatusesInPeriod(workspaceId, pid, OVERDUE_EXCLUDED), callerUserId);
        boolean paid = payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus(pid, callerUserId, PAYMENT_PAID);

        long approvedCount = 0;
        BigDecimal approvedRevenue = BigDecimal.ZERO;
        BigDecimal approvedBonus = BigDecimal.ZERO;
        Map<String, BrandAcc> byBrand = new LinkedHashMap<>();
        if (!paid) {
            if (period.getStatus() == PayrollPeriodStatus.OPEN) {
                List<TaskRepository.PayrollSnapshotRow> mine = taskRepository.findPayrollSnapshotRows(workspaceId, pid,
                                TaskStatusCatalog.SALARY_COMPLETED).stream()
                        .filter(row -> callerUserId.equals(row.getAssigneeId()))
                        .toList();
                PayrollFolderPaths.Resolver paths = payrollFolderPaths.forTasks(workspaceId,
                        mine.stream().map(TaskRepository.PayrollSnapshotRow::getClientId).toList(),
                        List.of());
                for (TaskRepository.PayrollSnapshotRow row : mine) {
                    approvedCount++;
                    approvedRevenue = approvedRevenue.add(orZero(row.getValue()));
                    byBrand.computeIfAbsent(Objects.toString(paths.of(row.getClientId(), null).brandName(), null),
                            BrandAcc::new).add(row.getValue(), true);
                }
                // Round D (review finding): the caller's adjustments of the period count too, as in the Salary page's base and
                // in what the Lock will pay — but not as tasks.
                for (PayrollPeriodItem item : payrollPeriodItemRepository
                        .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, pid,
                                callerUserId)) {
                    if (item.getKind() == PayrollPeriodItemKind.ADJUSTMENT) {
                        approvedRevenue = approvedRevenue.add(orZero(item.getValueVnd()));
                        byBrand.computeIfAbsent(item.getBrandName(), BrandAcc::new).add(item.getValueVnd(), false);
                    }
                }
            } else {
                for (PayrollPeriodItem item : payrollPeriodItemRepository
                        .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, pid,
                                callerUserId)) {
                    boolean isTask = item.getKind() == PayrollPeriodItemKind.TASK;
                    if (isTask) {
                        approvedCount++;
                    }
                    approvedRevenue = approvedRevenue.add(orZero(item.getValueVnd()));
                    byBrand.computeIfAbsent(item.getBrandName(), BrandAcc::new).add(item.getValueVnd(), isTask);
                }
                approvedBonus = monthlyBonusRepository.findByPayrollPeriodIdAndUserId(pid, callerUserId)
                        .filter(b -> workspaceId.equals(b.getWorkspaceId()))
                        .map(b -> orZero(b.getBonusAmount()))
                        .orElse(BigDecimal.ZERO);
            }
        }
        List<MyPendingPayResponse.BrandPay> brands = byBrand.values().stream()
                .sorted(Comparator.comparing((BrandAcc b) -> b.revenue, Comparator.reverseOrder())
                        .thenComparing(b -> Objects.toString(b.brandName, "")))
                .map(b -> MyPendingPayResponse.BrandPay.builder().brandName(b.brandName).taskCount(b.taskCount)
                        .revenue(clean(b.revenue)).build())
                .toList();

        return out.payrollPeriodId(pid)
                .periodName(period.getName())
                .periodStatus(period.getStatus().name())
                .pendingTaskCount(countOf(pending))
                .pendingRevenue(clean(revenueOf(pending)))
                .pendingPayout(clean(PayoutMoney.fromVnd(revenueOf(pending), currency, rate)))
                .overdueExcludedCount(countOf(overdue))
                .overdueExcludedRevenue(clean(revenueOf(overdue)))
                .overdueExcludedPayout(clean(PayoutMoney.fromVnd(revenueOf(overdue), currency, rate)))
                .approvedTaskCount(approvedCount)
                .approvedRevenue(clean(approvedRevenue))
                .approvedBonus(clean(approvedBonus))
                .approvedPayout(clean(PayoutMoney.fromVnd(approvedRevenue.add(approvedBonus), currency, rate)))
                .approvedByBrand(brands)
                .paid(paid)
                .build();
    }

    /**
     * BE-SAL (D2, plan §8.3): the caller's own rows of one period — the same door, default period and populations as
     * {@link #getMyPendingPay}, row by row. Other people's tasks of the period are read only as ids by the shared period query
     * and dropped before anything is built; nothing here is keyed by a user id from the request.
     */
    @Override
    public MyPayItemsResponse getMyPayItems(String callerUserId, String workspaceId, String periodId) {
        // Membership first (any role): a stranger and a random id get the same generic 1103 before anything is loaded.
        Workspace workspace = accessGuard.requireMember(callerUserId, workspaceId);
        entitlementsService.requireFeature(workspace.getProfileId(), PayrollAccessGuard.FEATURE);

        PayrollPeriod period = periodId != null && !periodId.isBlank()
                ? accessGuard.loadPeriod(workspaceId, periodId.trim())
                : payrollPeriodRepository.findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(workspaceId,
                        EnumSet.of(PayrollPeriodStatus.OPEN)).orElse(null);
        String currency = PayoutMoney.currencyOf(payoutCurrencyRepository
                .findByWorkspaceIdAndUserId(workspaceId, callerUserId).map(PayoutCurrency::getCurrency).orElse(null)).name();

        MyPayItemsResponse.MyPayItemsResponseBuilder out = MyPayItemsResponse.builder()
                .workspaceId(workspaceId)
                .payoutCurrency(currency);
        if (period == null) {
            return out.source(MyPayItemsResponse.SOURCE_LIVE).paid(false).items(List.of()).build();
        }
        String pid = period.getId();
        boolean snapshot = period.getStatus().isLockedOrClosed();

        // Live rows: In progress and Quá hạn in every status; Completed too while the period is OPEN (a LOCKED/CLOSED period
        // pays its snapshot instead). Kept to the caller's own before anything else is read.
        Set<String> liveStatuses = new HashSet<>(TaskStatusCatalog.PENDING_PAY);
        liveStatuses.addAll(OVERDUE_EXCLUDED);
        if (!snapshot) {
            liveStatuses.addAll(TaskStatusCatalog.SALARY_COMPLETED);
        }
        Set<String> myLiveTaskIds = new HashSet<>();
        for (TaskRepository.PayrollSnapshotRow row : taskRepository.findPayrollSnapshotRows(workspaceId, pid, liveStatuses)) {
            if (callerUserId.equals(row.getAssigneeId())) {
                myLiveTaskIds.add(row.getId());
            }
        }
        // The caller's own payroll items of the period: tasks and adjustments of a snapshot, adjustments of an OPEN period.
        List<PayrollPeriodItem> myItems = payrollPeriodItemRepository
                .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, pid, callerUserId).stream()
                .filter(item -> snapshot || item.getKind() == PayrollPeriodItemKind.ADJUSTMENT)
                .toList();

        Set<String> taskIds = new HashSet<>(myLiveTaskIds);
        myItems.stream().map(PayrollPeriodItem::getTaskId).filter(Objects::nonNull).forEach(taskIds::add);
        Map<String, Task> tasks = taskIds.isEmpty() ? Map.of() : taskRepository.findAllByIdInAndWorkspaceId(taskIds, workspaceId)
                .stream().collect(Collectors.toMap(Task::getId, Function.identity(), (a, b) -> a));

        List<Task> liveMine = myLiveTaskIds.stream().map(tasks::get).filter(Objects::nonNull)
                // Re-checked on the loaded row: still the caller's, still in this period.
                .filter(task -> callerUserId.equals(task.getAssigneeId()) && pid.equals(task.getPayrollPeriodId()))
                .toList();
        PayrollFolderPaths.Resolver paths = payrollFolderPaths.forTasks(workspaceId,
                liveMine.stream().map(Task::getClientId).toList(), List.of());

        Comparator<MyPayItemsResponse.Item> byDeadline = Comparator
                .comparing(MyPayItemsResponse.Item::getDeadline, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(item -> Objects.toString(item.getTitle(), ""), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(item -> Objects.toString(item.getTaskId(), ""));
        List<MyPayItemsResponse.Item> inProgress = new ArrayList<>();
        List<MyPayItemsResponse.Item> overdue = new ArrayList<>();
        List<MyPayItemsResponse.Item> approvedTasks = new ArrayList<>();
        for (Task task : liveMine) {
            String bucket = TaskStatusCatalog.PENDING_PAY.contains(task.getStatus()) ? MyPayItemsResponse.BUCKET_IN_PROGRESS
                    : OVERDUE_EXCLUDED.contains(task.getStatus()) ? MyPayItemsResponse.BUCKET_NOT_COUNTED_OVERDUE
                    : !snapshot && TaskStatusCatalog.SALARY_COMPLETED.contains(task.getStatus())
                    ? MyPayItemsResponse.BUCKET_APPROVED : null;
            if (bucket == null) {
                continue;
            }
            PayrollFolderPaths.Path path = paths.of(task.getClientId(), null);
            MyPayItemsResponse.Item item = MyPayItemsResponse.Item.builder()
                    .kind(MyPayItemsResponse.KIND_TASK)
                    .taskId(task.getId())
                    .title(task.getTitle())
                    .status(task.getStatus())
                    .bucket(bucket)
                    .brandName(path.brandName())
                    .projectName(path.projectName())
                    .valueVnd(clean(orZero(task.getValue())))
                    .deadline(TaskDeadlines.instant(task.getDeadline()))
                    .deadlineAllDay(task.getDeadline() != null && Boolean.TRUE.equals(task.getDeadlineAllDay()))
                    .deadlineTimeZone(task.getDeadline() == null ? null : TaskDeadlines.Value.of(task).timeZone())
                    .build();
            (switch (bucket) {
                case MyPayItemsResponse.BUCKET_IN_PROGRESS -> inProgress;
                case MyPayItemsResponse.BUCKET_NOT_COUNTED_OVERDUE -> overdue;
                default -> approvedTasks;
            }).add(item);
        }
        List<MyPayItemsResponse.Item> adjustments = new ArrayList<>();
        for (PayrollPeriodItem payItem : myItems) {
            boolean isTask = payItem.getKind() == PayrollPeriodItemKind.TASK;
            Task task = payItem.getTaskId() != null ? tasks.get(payItem.getTaskId()) : null;
            MyPayItemsResponse.Item item = MyPayItemsResponse.Item.builder()
                    .kind(isTask ? MyPayItemsResponse.KIND_TASK : MyPayItemsResponse.KIND_ADJUSTMENT)
                    .taskId(payItem.getTaskId())
                    .title(payItem.getTitle() != null ? payItem.getTitle() : task != null ? task.getTitle() : null)
                    // A snapshot task row was paid as Completed, whatever the live task became since.
                    .status(isTask ? TaskStatusCatalog.COMPLETED : null)
                    .bucket(MyPayItemsResponse.BUCKET_APPROVED)
                    .brandName(payItem.getBrandName())
                    .projectName(payItem.getProjectName())
                    .valueVnd(clean(orZero(payItem.getValueVnd())))
                    .reason(isTask ? null : payItem.getReason())
                    .deadline(task != null ? TaskDeadlines.instant(task.getDeadline()) : null)
                    .deadlineAllDay(task != null && task.getDeadline() != null && Boolean.TRUE.equals(task.getDeadlineAllDay()))
                    .deadlineTimeZone(task == null || task.getDeadline() == null ? null : TaskDeadlines.Value.of(task).timeZone())
                    .build();
            (isTask ? approvedTasks : adjustments).add(item);
        }
        inProgress.sort(byDeadline);
        overdue.sort(byDeadline);
        approvedTasks.sort(byDeadline);

        List<MyPayItemsResponse.Item> items = new ArrayList<>(inProgress.size() + overdue.size() + approvedTasks.size()
                + adjustments.size());
        items.addAll(inProgress);
        items.addAll(overdue);
        items.addAll(approvedTasks);
        items.addAll(adjustments);
        return out.payrollPeriodId(pid)
                .periodName(period.getName())
                .periodStatus(period.getStatus().name())
                .source(snapshot ? MyPayItemsResponse.SOURCE_SNAPSHOT : MyPayItemsResponse.SOURCE_LIVE)
                .paid(payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus(pid, callerUserId, PAYMENT_PAID))
                .items(items)
                .build();
    }

    // ------------------------------------------------------------------------------------------------------------ helpers

    private Map<String, User> usersById(Collection<String> ids) {
        Set<String> wanted = ids.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (wanted.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(wanted).stream().collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));
    }

    private static EditorAcc acc(Map<String, EditorAcc> editors, String userId) {
        if (userId == null) {
            return null;
        }
        return editors.computeIfAbsent(userId, EditorAcc::new);
    }

    private static TaskRepository.AssigneeRevenueProjection callersRow(List<TaskRepository.AssigneeRevenueProjection> rows,
                                                                        String callerUserId) {
        return rows.stream().filter(row -> callerUserId.equals(row.getAssigneeId())).findFirst().orElse(null);
    }

    private static long countOf(TaskRepository.AssigneeRevenueProjection p) {
        return p == null || p.getTaskCount() == null ? 0L : p.getTaskCount();
    }

    private static BigDecimal revenueOf(TaskRepository.AssigneeRevenueProjection p) {
        return p == null || p.getTotalValue() == null ? BigDecimal.ZERO : p.getTotalValue();
    }

    static String displayName(String nickname, String username) {
        if (nickname != null && !nickname.isBlank()) {
            return nickname;
        }
        return username != null ? username : "";
    }

    /** Brand › Project › Sub-folder of a breakdown row (ids and the names shown). */
    record BreakdownKey(Integer clientId, String projectFolderId, String brandName, String projectName,
                        String projectFolderName) {
    }

    private static final class BreakdownAcc {
        long taskCount;
        BigDecimal total = BigDecimal.ZERO;
    }

    /** One editor of the Salary page while it is being assembled. */
    private static final class EditorAcc {
        final String userId;
        long taskCount;
        BigDecimal taskTotal = BigDecimal.ZERO;
        BigDecimal adjustmentTotal = BigDecimal.ZERO;
        final List<PayrollPeriodItem> adjustments = new ArrayList<>();
        final Map<BreakdownKey, BreakdownAcc> breakdown = new LinkedHashMap<>();
        MonthlyBonus bonus;
        long pendingCount;
        BigDecimal pendingRevenue = BigDecimal.ZERO;
        long overdueCount;
        BigDecimal overdueRevenue = BigDecimal.ZERO;

        EditorAcc(String userId) {
            this.userId = userId;
        }

        void addTask(BigDecimal value, BreakdownKey key) {
            BigDecimal v = orZero(value);
            taskCount++;
            taskTotal = taskTotal.add(v);
            BreakdownAcc group = breakdown.computeIfAbsent(key, k -> new BreakdownAcc());
            group.taskCount++;
            group.total = group.total.add(v);
        }

        void addAdjustment(PayrollPeriodItem item) {
            adjustments.add(item);
            adjustmentTotal = adjustmentTotal.add(orZero(item.getValueVnd()));
        }
    }

    private static final class BrandAcc {
        final String brandName;
        long taskCount;
        BigDecimal revenue = BigDecimal.ZERO;

        BrandAcc(String brandName) {
            this.brandName = brandName;
        }

        void add(BigDecimal value, boolean isTask) {
            if (isTask) {
                taskCount++;
            }
            revenue = revenue.add(orZero(value));
        }
    }
}
