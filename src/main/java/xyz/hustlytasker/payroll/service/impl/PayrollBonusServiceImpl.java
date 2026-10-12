package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodLockResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;
import xyz.hustlytasker.payroll.entity.BonusTier;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.entity.PayoutCurrency;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.rank.RankGrader;
import xyz.hustlytasker.payroll.repository.BonusTierRepository;
import xyz.hustlytasker.payroll.repository.ErrorLogRepository;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayoutCurrencyRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollBonusService;
import xyz.hustlytasker.payroll.util.BonusTierRanking;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollAmounts;
import xyz.hustlytasker.payroll.util.PayrollFolderPaths;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §2.4, §4.5, §5) — Lock ("Calculate bonuses") and Unlock ("Revert bonuses")
 * of one {@code PayrollPeriod}. Replaces the workspace-cycle flow (F13 clusters 2 and 5): no {@code PayrollLock}, no
 * {@code BonusConfig}, no workspace cycle is read or written any more.
 *
 * <h2>Lock</h2>
 * One transaction: guard (workspace ADMIN, Profile ADMIN, write allowed, PAYROLL_FULL) → {@code pg_advisory_xact_lock}
 * {@code "payroll:period:{id}"} → read the period (AFTER the lock, so a second click sees the first one's LOCKED) → must be
 * OPEN (1197 otherwise) → no PAID row in it (1357) → the snapshot: one {@code PayrollPeriodItem} (TASK) per Completed task
 * of the period with an editor, archived ones included, with its pay, editor currency/amount, title, client / Brand /
 * Project / Sub-folder names and ids, completion time → one {@code MonthlyRank} per editor (snapshot base, task count,
 * penalties of the period's tasks, payout currency; letter still "UNRANKED", D8 shadow mode) → bonuses from the profile's
 * {@code BonusTier}s ({@link BonusTierRanking}: base desc, then tasks desc, then userId) → {@code casLock} → audit
 * {@code payroll.bonus_calculated} (best-effort).
 *
 * <p>Task writes that change what the snapshot holds (period moves, status moves into/out of Completed or cancelled) take the
 * same key in SHARED mode ({@code task.util.TaskPayrollPeriods}): they either commit before the snapshot is read or wait and
 * then see the period LOCKED (1197). Two Locks of one period: the second waits, then reads LOCKED and gets 1197 — one
 * snapshot, no duplicate, no 500 ({@code PayrollPeriodLifecycleIntegrationTest}).
 *
 * <h2>Unlock</h2>
 * Same guard and lock; LOCKED only (OPEN → 1355, CLOSED → 1197 — a closed period never reopens); refused (1357) while a PAID
 * row exists in the period, or while an adjustment of another period points at one of its items (plan §5 H4 — its FK would
 * refuse the delete anyway). Deletes the TASK items (adjustments stay), bonuses and ranks → {@code casUnlock} → audit
 * {@code payroll.bonus_reverted} BARE (hard deletes, inside the transaction: the {@code AuditLogService} rule).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollBonusServiceImpl implements PayrollBonusService {

    private final PayrollAccessGuard accessGuard;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final TaskRepository taskRepository;
    private final ErrorLogRepository errorLogRepository;
    private final BonusTierRepository bonusTierRepository;
    private final MonthlyRankRepository monthlyRankRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollRepository payrollRepository;
    private final PayoutCurrencyRepository payoutCurrencyRepository;
    private final PayrollFolderPaths payrollFolderPaths;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    @Transactional
    public PayrollPeriodLockResponse lock(String callerUserId, String workspaceId, String periodId) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String profileId = workspace.getProfileId();
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() != PayrollPeriodStatus.OPEN) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
        }
        // Payments are recorded in LOCKED/CLOSED periods only; a PAID row in an OPEN one predates that rule (legacy).
        if (payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(workspaceId, periodId, Payroll.STATUS_PAID)) {
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS);
        }

        List<TaskRepository.PayrollSnapshotRow> rows = taskRepository.findPayrollSnapshotRows(workspaceId, periodId,
                TaskStatusCatalog.SALARY_COMPLETED);
        if (rows.isEmpty()) {
            throw new AppException(ErrorCode.PAYROLL_NO_COMPLETED_TASKS);
        }
        // A task is paid in ONE period, ever (plan §5). Through the API a snapshotted task never leaves its LOCKED/CLOSED
        // period, so this is a guard against data changed by hand: refuse with a clear code instead of the unique's 500.
        List<String> alreadySnapshotted = payrollPeriodItemRepository.findTaskIdsHoldingTaskItem(
                rows.stream().map(TaskRepository.PayrollSnapshotRow::getId).toList());
        if (!alreadySnapshotted.isEmpty()) {
            log.warn("payroll.lock.refused period={} workspace={} tasksAlreadyInAnotherSnapshot={}", periodId, workspaceId,
                    alreadySnapshotted);
            throw new AppException(ErrorCode.TASK_ASSIGNEE_ALREADY_PAID,
                    alreadySnapshotted.size() + " task của kỳ này đã nằm trong bản chụp lương của một kỳ khác");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        // Leftovers of the pre-period flow on a legacy OPEN period (bonus/rank rows of a cycle never locked): replaced.
        monthlyBonusRepository.deleteByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId);
        monthlyRankRepository.deleteByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId);

        // 1. The snapshot.
        PayrollFolderPaths.Resolver paths = payrollFolderPaths.forTasks(workspaceId,
                rows.stream().map(TaskRepository.PayrollSnapshotRow::getClientId).filter(Objects::nonNull).toList(),
                rows.stream().map(TaskRepository.PayrollSnapshotRow::getProjectFolderId).filter(Objects::nonNull).toList());
        List<PayrollPeriodItem> items = new ArrayList<>(rows.size());
        Map<String, EditorTotals> byEditor = new TreeMap<>();
        for (TaskRepository.PayrollSnapshotRow row : rows) {
            PayrollFolderPaths.Path path = paths.of(row.getClientId(), row.getProjectFolderId());
            BigDecimal value = row.getValue() != null ? row.getValue() : BigDecimal.ZERO;
            items.add(PayrollPeriodItem.builder()
                    .payrollPeriodId(periodId)
                    .workspaceId(workspaceId)
                    .kind(PayrollPeriodItemKind.TASK)
                    .taskId(row.getId())
                    .assigneeId(row.getAssigneeId())
                    .valueVnd(value)
                    .editorCurrency(row.getEditorCurrency())
                    .editorAmount(row.getEditorAmount())
                    .title(row.getTitle())
                    .clientId(row.getClientId())
                    .clientName(path.clientName())
                    .brandName(path.brandName())
                    .projectName(path.projectName())
                    .projectFolderId(row.getProjectFolderId())
                    .projectFolderName(path.projectFolderName())
                    .completedAt(row.getCompletedAt())
                    .reconstructed(false)
                    .createdById(callerUserId)
                    .build());
            byEditor.computeIfAbsent(row.getAssigneeId(), id -> new EditorTotals()).add(value);
        }
        payrollPeriodItemRepository.saveAll(items);

        // 2. One summary per editor: the snapshot's editors and whoever was penalised on the period's tasks.
        Map<String, Integer> penalties = errorLogRepository.sumCalculatedScoreByUserIdForPeriod(workspaceId, periodId).stream()
                .collect(Collectors.toMap(ErrorLogRepository.UserPenaltyProjection::getUserId,
                        p -> p.getTotalPenalty() != null ? p.getTotalPenalty() : 0, Integer::sum));
        Map<String, String> payoutCurrencies = payoutCurrencyRepository.findByWorkspaceId(workspaceId).stream()
                .collect(Collectors.toMap(PayoutCurrency::getUserId, PayoutCurrency::getCurrency, (a, b) -> a));

        List<BonusTierRanking.EditorBase> editors = byEditor.entrySet().stream()
                .map(e -> new BonusTierRanking.EditorBase(e.getKey(), e.getValue().base, e.getValue().count))
                .toList();
        List<BonusTierRanking.Tier> tiers = tiersOf(bonusTierRepository.findByProfileIdOrderByRankAsc(profileId));
        Map<String, BonusTierRanking.Award> awards = BonusTierRanking.award(editors, tiers).stream()
                .collect(Collectors.toMap(BonusTierRanking.Award::userId, Function.identity(), (a, b) -> a, LinkedHashMap::new));

        List<String> summaryOrder = new ArrayList<>(BonusTierRanking.rank(editors).stream()
                .map(BonusTierRanking.EditorBase::userId).toList());
        new TreeSet<>(penalties.keySet()).stream().filter(id -> !byEditor.containsKey(id)).forEach(summaryOrder::add);

        Map<String, Integer> shadowGrades = new HashMap<>();
        List<MonthlyRank> ranks = new ArrayList<>(summaryOrder.size());
        List<PayrollPeriodLockResponse.EditorSummary> summaries = new ArrayList<>(summaryOrder.size());
        for (String userId : summaryOrder) {
            EditorTotals totals = byEditor.get(userId);
            BigDecimal base = totals != null ? totals.base : BigDecimal.ZERO;
            int taskCount = totals != null ? totals.count : 0;
            int totalPenalty = penalties.getOrDefault(userId, 0);
            double errorRate = RankGrader.errorRateOf(totalPenalty, taskCount);
            shadowGrades.merge(RankGrader.grade(errorRate), 1, Integer::sum);
            String currency = payoutCurrencies.getOrDefault(userId, "VND");
            ranks.add(MonthlyRank.builder()
                    .userId(userId)
                    .payrollPeriodId(periodId)
                    .month(period.getLegacyMonth())
                    .year(period.getLegacyYear())
                    .workspaceId(workspaceId)
                    .profileId(profileId)
                    .baseVnd(base)
                    .payoutCurrency(currency)
                    .totalTasks(taskCount)
                    .totalPenalty(totalPenalty)
                    .errorRate(errorRate)
                    // D8 shadow mode: the letter is never stored yet, whatever the grader says (log line below only).
                    .rank("UNRANKED")
                    .isLocked(false)
                    .build());
            BonusTierRanking.Award award = awards.get(userId);
            summaries.add(PayrollPeriodLockResponse.EditorSummary.builder()
                    .userId(userId)
                    .baseVnd(PayrollAmounts.clean(base))
                    .taskCount(taskCount)
                    .totalPenalty(totalPenalty)
                    .payoutCurrency(currency)
                    .bonusRank(award != null ? award.rank() : null)
                    .bonusPercent(award != null ? PayrollAmounts.clean(award.percent()) : null)
                    .bonusAmount(award != null ? PayrollAmounts.clean(award.bonusAmount()) : null)
                    .build());
        }
        monthlyRankRepository.saveAll(ranks);
        log.info("[F13 D8 shadow] workspace={} period={} would-be rank distribution={}", workspaceId, periodId, shadowGrades);

        // 3. Bonuses.
        List<MonthlyBonus> bonuses = new ArrayList<>(awards.size());
        for (BonusTierRanking.Award award : awards.values()) {
            bonuses.add(MonthlyBonus.builder()
                    .userId(award.userId())
                    .payrollPeriodId(periodId)
                    .month(period.getLegacyMonth())
                    .year(period.getLegacyYear())
                    .rank(award.rank())
                    .revenue(award.baseVnd())
                    .executionTimeHours(0d) // D7 — legacy-only value, never reconstructed.
                    .bonusPercent(award.percent())
                    .bonusAmount(award.bonusAmount())
                    .calculatedAt(now)
                    .workspaceId(workspaceId)
                    .profileId(profileId)
                    .build());
        }
        monthlyBonusRepository.saveAll(bonuses);

        // 4. OPEN -> LOCKED (flushes the inserts above first). Under the advisory lock nothing else moved it: 0 = a bug.
        if (payrollPeriodRepository.casLock(periodId, now, callerUserId, period.getVersion()) != 1) {
            throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
        }

        // P7 F1 — best-effort (the period row keeps lockedAt/lockedById as its own trace); record() is REQUIRES_NEW.
        try {
            auditLogService.record(workspaceId, profileId, callerUserId,
                    "payroll.bonus_calculated", "PayrollPeriod", periodId);
        } catch (RuntimeException e) {
            log.warn("payroll.bonus.audit_write_failed action=calculated period={}", periodId, e);
        }

        PayrollPeriod locked = payrollPeriodRepository.findById(periodId).orElseThrow();
        return PayrollPeriodLockResponse.builder()
                .period(PayrollPeriodResponse.fromEntity(locked))
                .snapshotTaskCount(items.size())
                .editors(summaries)
                .bonuses(bonuses.stream().map(PayrollBonusServiceImpl::bonusResponse).toList())
                .build();
    }

    @Override
    @Transactional
    public PayrollPeriodResponse unlock(String callerUserId, String workspaceId, String periodId) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() == PayrollPeriodStatus.OPEN) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED);
        }
        if (period.getStatus() == PayrollPeriodStatus.CLOSED) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
        }
        // Unlocking under a recorded payment would drop the snapshot and bonus that payment was computed from.
        if (payrollRepository.existsByWorkspaceIdAndPayrollPeriodIdAndStatus(workspaceId, periodId, Payroll.STATUS_PAID)) {
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS);
        }
        // Plan §5 H4: an adjustment elsewhere already made up a change of one of this period's items.
        if (payrollPeriodItemRepository.existsAdjustmentAgainstPeriod(workspaceId, periodId)) {
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS,
                    "một kỳ khác đã có điều chỉnh bù cho task của kỳ này — xoá điều chỉnh đó trước");
        }

        try {
            payrollPeriodItemRepository.deleteByWorkspaceIdAndPayrollPeriodIdAndKind(workspaceId, periodId,
                    PayrollPeriodItemKind.TASK);
        } catch (DataIntegrityViolationException e) {
            // Backstop of the check above (an adjustment creation holds this period's lock too, so it cannot slip in): the
            // "sourceItemId" FK refused the delete — same answer as the check, never a 500.
            throw new AppException(ErrorCode.PAYROLL_HAS_PAYMENTS,
                    "một kỳ khác đã có điều chỉnh bù cho task của kỳ này — xoá điều chỉnh đó trước");
        }
        monthlyBonusRepository.deleteByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId);
        monthlyRankRepository.deleteByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId);
        if (payrollPeriodRepository.casUnlock(periodId, LocalDateTime.now(clock), period.getVersion()) != 1) {
            throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
        }

        // P7 F1 — BARE: the snapshot, bonuses and ranks are hard-deleted (nothing else tells that a Lock was undone) and we
        // are inside the business transaction, so a failed audit rolls the Unlock back (AuditLogService rule (a)+(b)).
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.bonus_reverted", "PayrollPeriod", periodId);

        return PayrollPeriodResponse.fromEntity(payrollPeriodRepository.findById(periodId).orElseThrow());
    }

    private static MonthlyBonusResponse bonusResponse(MonthlyBonus bonus) {
        MonthlyBonusResponse response = MonthlyBonusResponse.fromEntity(bonus);
        response.setRevenue(PayrollAmounts.clean(response.getRevenue()));
        response.setBonusPercent(PayrollAmounts.clean(response.getBonusPercent()));
        response.setBonusAmount(PayrollAmounts.clean(response.getBonusAmount()));
        return response;
    }

    /** One editor's snapshot base (dong) and TASK item count. */
    private static final class EditorTotals {
        private BigDecimal base = BigDecimal.ZERO;
        private int count;

        private void add(BigDecimal value) {
            base = base.add(value);
            count++;
        }
    }

    /** The profile's tiers as the ranking algorithm takes them (a null {@code enabled} counts as off). */
    static List<BonusTierRanking.Tier> tiersOf(List<BonusTier> tiers) {
        return tiers.stream()
                .map(t -> new BonusTierRanking.Tier(t.getRank(), Boolean.TRUE.equals(t.getEnabled()), t.getPercent()))
                .toList();
    }
}
