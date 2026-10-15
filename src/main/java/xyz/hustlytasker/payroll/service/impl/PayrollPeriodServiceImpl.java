package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ClosePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.RenamePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.response.ClosePayrollPeriodResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodListResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollPeriodService;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.payroll.util.PayrollAmounts;
import xyz.hustlytasker.payroll.util.PayrollCloseRule;
import xyz.hustlytasker.payroll.util.PayrollPeriodNames;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §4.5) — list, create, rename, delete and Close of a workspace's periods.
 *
 * <p><b>Guards.</b> List: any member ({@link PayrollAccessGuard#requireMember}); money in the quick totals only for workspace
 * ADMIN/OWNER who are also Profile ADMIN (round D: the Salary page's read rule, {@link PayrollAccessGuard#canReadPayroll}). Writes: {@link PayrollAccessGuard#requireWriter}. Rename,
 * delete and Close take the period's advisory lock (the one Lock/Unlock take) before reading it.
 *
 * <p><b>Names</b> are labels, trimmed, unique per workspace ignoring case (1606, backed by the V80 index — a race surfaces as
 * the unique violation and is answered 1606 too). A blank name at create = the suggestion: the month after the newest
 * period's month, in English ({@link PayrollPeriodNames#suggestNext}).
 *
 * <p><b>Close.</b> LOCKED only. What happens to each task is {@link PayrollCloseRule}: the snapshot's tasks (and Completed
 * tasks without an editor) stay; every other task that can still be paid is "unfinished" — not Completed, or Completed with
 * an editor but not in the snapshot (review fix ka-final: a legacy snapshot cut at the editor's payment, an editor added after
 * the Lock — kept, it would never be paid) — and must move; cancelled tasks are detached (no period: a restored one shows in
 * "Tasks without a period", so nothing is ever worked on inside a CLOSED period unpaid, and an old month needs no extra OPEN
 * period to hold its cancelled tasks). With {@code moveUnfinishedTo} (an OPEN period of the workspace) the unfinished tasks
 * are relabelled in one versioned bulk update — on purpose NOT through the task module's {@code setPayrollPeriod}, whose
 * "source must be OPEN" rule this move bypasses; without it, 1605. Both periods are held (exclusive, id order — the order
 * task moves hold them shared) so the target cannot be locked while tasks move in. Then CLOSED, for good; the response lists
 * the snapshot's editors with no PAID row yet (a warning: payment stays possible after Close, plan §10.2).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollPeriodServiceImpl implements PayrollPeriodService {

    static final int NAME_MAX_LENGTH = 100;

    private final PayrollAccessGuard accessGuard;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final PayrollRepository payrollRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public PayrollPeriodListResponse listPeriods(String callerUserId, String workspaceId) {
        Workspace workspace = accessGuard.requireMember(callerUserId, workspaceId);
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> member.getRole().isAtLeast(WorkspaceRole.ADMIN))
                .orElse(false);
        // Round D (review finding): the money totals follow the Salary page's read rule (workspace ADMIN who is also Profile
        // ADMIN) — a workspace ADMIN refused the Salary page (1103) must not read its totals here. Counts stay with admins.
        boolean money = admin && accessGuard.canReadPayroll(callerUserId, workspace);

        List<PayrollPeriod> periods = payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(workspaceId);
        Map<String, TaskRepository.PeriodTaskStats> taskStats = taskRepository
                .payrollPeriodTaskStats(workspaceId, TaskStatusCatalog.SALARY_COMPLETED).stream()
                .collect(Collectors.toMap(TaskRepository.PeriodTaskStats::getPayrollPeriodId, Function.identity(), (a, b) -> a));
        Map<String, PayrollPeriodItemRepository.PeriodItemTotals> itemTotals = money
                ? payrollPeriodItemRepository.sumByPeriodForWorkspace(workspaceId).stream()
                .collect(Collectors.toMap(PayrollPeriodItemRepository.PeriodItemTotals::getPayrollPeriodId, Function.identity(),
                        (a, b) -> a))
                : Map.of();
        Map<String, BigDecimal> bonusTotals = money
                ? monthlyBonusRepository.sumBonusByPeriodForWorkspace(workspaceId).stream()
                .collect(Collectors.toMap(MonthlyBonusRepository.PeriodBonusTotal::getPayrollPeriodId,
                        MonthlyBonusRepository.PeriodBonusTotal::getBonusTotal, (a, b) -> a))
                : Map.of();
        Map<String, Long> unfinished = PayrollCloseRule.unfinishedCounts(payrollPeriodItemRepository, workspaceId);

        List<PayrollPeriodResponse> rows = periods.stream()
                .map(period -> withTotals(period, taskStats.get(period.getId()), unfinished.getOrDefault(period.getId(), 0L),
                        money, itemTotals.get(period.getId()), bonusTotals.get(period.getId())))
                .toList();
        String defaultPeriodId = periods.stream()
                .filter(period -> period.getStatus() == PayrollPeriodStatus.OPEN)
                .map(PayrollPeriod::getId)
                .findFirst()
                .orElse(null);

        return PayrollPeriodListResponse.builder()
                .periods(rows)
                .defaultPeriodId(defaultPeriodId)
                .suggestedName(suggestedName(periods))
                .tasksWithoutPeriodCount(admin
                        ? taskRepository.countByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalse(workspaceId) : null)
                .build();
    }

    @Override
    @Transactional
    public PayrollPeriodResponse createPeriod(String callerUserId, String workspaceId, CreatePayrollPeriodRequest request) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String name = normalise(request != null ? request.getName() : null);
        if (name == null) {
            name = suggestedName(payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(workspaceId));
        }
        requireValidLength(name);
        if (payrollPeriodRepository.existsByWorkspaceIdAndNameIgnoreCase(workspaceId, name)) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN);
        }

        PayrollPeriod saved;
        try {
            saved = payrollPeriodRepository.saveAndFlush(PayrollPeriod.builder()
                    .workspaceId(workspaceId)
                    .profileId(workspace.getProfileId())
                    .name(name)
                    .status(PayrollPeriodStatus.OPEN)
                    .openedAt(LocalDateTime.now(clock))
                    .openedById(callerUserId)
                    .build());
        } catch (DataIntegrityViolationException e) {
            // Two creates with one name at once: the V80 unique index decides, the loser gets the same answer as a pre-check.
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN);
        }

        // P7 F1 — best-effort: the period row itself (openedAt/openedById) is the trace.
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.period_created", "PayrollPeriod", saved.getId(), null, Map.of("name", name));
        } catch (RuntimeException e) {
            log.warn("payroll.period.audit_write_failed action=created period={}", saved.getId(), e);
        }
        return withTotals(saved, null, 0L, true, null, null);
    }

    @Override
    @Transactional
    public PayrollPeriodResponse renamePeriod(String callerUserId, String workspaceId, String periodId,
                                              RenamePayrollPeriodRequest request) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String name = normalise(request != null ? request.getName() : null);
        if (name == null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Tên kỳ lương không được để trống");
        }
        requireValidLength(name);
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        String oldName = period.getName();
        if (name.equals(oldName)) {
            return PayrollPeriodResponse.fromEntity(period);
        }
        if (payrollPeriodRepository.existsOtherByWorkspaceIdAndNameIgnoreCase(workspaceId, name, periodId)) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN);
        }
        int changed;
        try {
            changed = payrollPeriodRepository.casRename(periodId, name, LocalDateTime.now(clock), period.getVersion());
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NAME_TAKEN);
        }
        if (changed != 1) {
            throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
        }

        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.period_renamed", "PayrollPeriod", periodId, Map.of("name", oldName), Map.of("name", name));
        } catch (RuntimeException e) {
            log.warn("payroll.period.audit_write_failed action=renamed period={}", periodId, e);
        }
        return PayrollPeriodResponse.fromEntity(payrollPeriodRepository.findById(periodId).orElseThrow());
    }

    @Override
    @Transactional
    public void deletePeriod(String callerUserId, String workspaceId, String periodId) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() != PayrollPeriodStatus.OPEN
                || taskRepository.existsByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId)
                || payrollPeriodItemRepository.existsByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId)
                || payrollRepository.existsByWorkspaceIdAndPayrollPeriodId(workspaceId, periodId)) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY);
        }
        int deleted;
        try {
            deleted = payrollPeriodRepository.casDeleteOpen(periodId, period.getVersion());
        } catch (DataIntegrityViolationException e) {
            // Whatever else still points at it (a bonus/rank row, a task created this instant): the FKs are RESTRICT.
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_EMPTY);
        }
        if (deleted != 1) {
            throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
        }
        // P7 F1 — BARE: a hard delete inside the business transaction — without this row nothing tells the period existed.
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.period_deleted", "PayrollPeriod", periodId, Map.of("name", period.getName()), null);
    }

    @Override
    @Transactional
    public ClosePayrollPeriodResponse closePeriod(String callerUserId, String workspaceId, String periodId,
                                                  ClosePayrollPeriodRequest request) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        if (request == null || !Boolean.TRUE.equals(request.getReviewed())) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Cần xác nhận đã xem lại kỳ lương trước khi đóng");
        }
        String targetId = request.getMoveUnfinishedTo() == null || request.getMoveUnfinishedTo().isBlank()
                ? null : request.getMoveUnfinishedTo().strip();

        // Both periods, exclusive, in id order — the order task moves take them in shared mode, so nobody waits crosswise.
        TreeSet<String> held = new TreeSet<>();
        held.add(periodId);
        if (targetId != null) {
            held.add(targetId);
        }
        held.forEach(accessGuard::lockPeriod);

        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() == PayrollPeriodStatus.OPEN) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_NOT_LOCKED);
        }
        if (period.getStatus() == PayrollPeriodStatus.CLOSED) {
            throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
        }

        List<String> unfinished = PayrollCloseRule.idsToMove(payrollPeriodItemRepository, workspaceId, periodId);
        int moved = 0;
        String movedTo = null;
        if (!unfinished.isEmpty()) {
            // Round E (owner Q1=B): a task on a client invoice of this period moves like any other — the invoice keeps the
            // period it was issued for, the editor is paid in the task's new period.
            if (targetId == null) {
                throw new AppException(ErrorCode.PAYROLL_PERIOD_HAS_UNFINISHED_TASKS, unfinished.size() + " task");
            }
            PayrollPeriod target = accessGuard.loadPeriod(workspaceId, targetId);
            if (target.getStatus() != PayrollPeriodStatus.OPEN) {
                throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
            }
            moved = PayrollCloseRule.move(payrollPeriodItemRepository, workspaceId, periodId, targetId);
            movedTo = targetId;
        }
        List<String> detachedIds = PayrollCloseRule.idsToDetach(payrollPeriodItemRepository, workspaceId, periodId);
        int detached = detachedIds.isEmpty() ? 0 : PayrollCloseRule.detach(payrollPeriodItemRepository, workspaceId, periodId);

        LocalDateTime now = LocalDateTime.now(clock);
        if (payrollPeriodRepository.casClose(periodId, now, callerUserId, period.getVersion()) != 1) {
            throw new AppException(ErrorCode.PAYROLL_CALCULATION_RACE_LOST);
        }

        List<ClosePayrollPeriodResponse.UnpaidEditor> unpaid = unpaidEditors(workspaceId, periodId);

        // P7 F1 — best-effort: the period keeps closedAt/closedById, and each moved task its new label.
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("status", PayrollPeriodStatus.CLOSED.name());
        after.put("movedTaskCount", moved);
        after.put("movedToPeriodId", movedTo);
        after.put("movedTaskIds", movedTo != null ? unfinished : List.of());
        after.put("detachedTaskCount", detached);
        after.put("detachedTaskIds", detachedIds);
        after.put("unpaidEditorCount", unpaid.size());
        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.period_closed", "PayrollPeriod", periodId,
                    Map.of("status", PayrollPeriodStatus.LOCKED.name()), after);
        } catch (RuntimeException e) {
            log.warn("payroll.period.audit_write_failed action=closed period={}", periodId, e);
        }

        return ClosePayrollPeriodResponse.builder()
                .period(PayrollPeriodResponse.fromEntity(payrollPeriodRepository.findById(periodId).orElseThrow()))
                .movedTaskCount(moved)
                .movedToPeriodId(movedTo)
                .detachedTaskCount(detached)
                .unpaidEditors(unpaid)
                .build();
    }

    /** The snapshot's editors (items or bonus) with something to pay and no PAID row in the period — largest first. */
    private List<ClosePayrollPeriodResponse.UnpaidEditor> unpaidEditors(String workspaceId, String periodId) {
        Map<String, BigDecimal> pay = new HashMap<>();
        payrollPeriodItemRepository.sumByAssigneeForPeriod(workspaceId, periodId).forEach(t ->
                pay.put(t.getAssigneeId(), PayrollAmounts.orZero(t.getTaskTotal()).add(PayrollAmounts.orZero(t.getAdjustmentTotal()))));
        Map<String, BigDecimal> bonus = new HashMap<>();
        for (MonthlyBonus b : monthlyBonusRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByRankAsc(workspaceId, periodId)) {
            bonus.merge(b.getUserId(), PayrollAmounts.orZero(b.getBonusAmount()), BigDecimal::add);
        }
        Set<String> paid = payrollRepository.findByWorkspaceIdAndPayrollPeriodIdOrderByUserIdAscCreatedAtDesc(workspaceId, periodId)
                .stream()
                .filter(row -> Payroll.STATUS_PAID.equals(row.getStatus()))
                .map(Payroll::getUserId)
                .collect(Collectors.toSet());

        TreeSet<String> candidates = new TreeSet<>(pay.keySet());
        candidates.addAll(bonus.keySet());
        candidates.removeAll(paid);
        candidates.removeIf(userId -> PayrollAmounts.orZero(pay.get(userId)).add(PayrollAmounts.orZero(bonus.get(userId)))
                .signum() == 0);
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<String, User> users = userRepository.findAllById(candidates).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        List<ClosePayrollPeriodResponse.UnpaidEditor> result = new ArrayList<>();
        for (String userId : candidates) {
            BigDecimal payVnd = PayrollAmounts.orZero(pay.get(userId));
            BigDecimal bonusVnd = PayrollAmounts.orZero(bonus.get(userId));
            User user = users.get(userId);
            result.add(ClosePayrollPeriodResponse.UnpaidEditor.builder()
                    .userId(userId)
                    .username(user != null ? user.getUsername() : null)
                    .nickname(user != null ? user.getNickname() : null)
                    .payVnd(PayrollAmounts.clean(payVnd))
                    .bonusVnd(PayrollAmounts.clean(bonusVnd))
                    .totalVnd(PayrollAmounts.clean(payVnd.add(bonusVnd)))
                    .build());
        }
        result.sort(Comparator.comparing(ClosePayrollPeriodResponse.UnpaidEditor::getTotalVnd, Comparator.reverseOrder())
                .thenComparing(ClosePayrollPeriodResponse.UnpaidEditor::getUserId));
        return result;
    }

    private PayrollPeriodResponse withTotals(PayrollPeriod period, TaskRepository.PeriodTaskStats stats, long unfinished,
                                             boolean money, PayrollPeriodItemRepository.PeriodItemTotals items,
                                             BigDecimal bonusTotal) {
        PayrollPeriodResponse response = PayrollPeriodResponse.fromEntity(period);
        long taskCount = stats != null && stats.getTaskCount() != null ? stats.getTaskCount() : 0L;
        long completed = stats != null && stats.getCompletedCount() != null ? stats.getCompletedCount() : 0L;
        response.setTaskCount(taskCount);
        response.setCompletedTaskCount(completed);
        response.setUnfinishedTaskCount(unfinished);
        if (money) {
            BigDecimal adjustments = items != null ? PayrollAmounts.orZero(items.getAdjustmentTotal()) : BigDecimal.ZERO;
            BigDecimal pay = period.getStatus() == PayrollPeriodStatus.OPEN
                    ? (stats != null ? PayrollAmounts.orZero(stats.getCompletedValue()) : BigDecimal.ZERO)
                    : (items != null ? PayrollAmounts.orZero(items.getTaskTotal()) : BigDecimal.ZERO);
            response.setPayTotalVnd(PayrollAmounts.clean(pay.add(adjustments)));
            response.setBonusTotalVnd(PayrollAmounts.clean(PayrollAmounts.orZero(bonusTotal)));
        }
        return response;
    }

    private String suggestedName(List<PayrollPeriod> newestFirst) {
        Set<String> taken = newestFirst.stream()
                .map(period -> period.getName().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        return PayrollPeriodNames.suggestNext(newestFirst.isEmpty() ? null : newestFirst.get(0), YearMonth.now(clock),
                name -> taken.contains(name.toLowerCase(Locale.ROOT)));
    }

    /** Trimmed name; null when absent or blank. */
    private static String normalise(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void requireValidLength(String name) {
        if (name.length() > NAME_MAX_LENGTH) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Tên kỳ lương tối đa " + NAME_MAX_LENGTH + " ký tự");
        }
    }
}
