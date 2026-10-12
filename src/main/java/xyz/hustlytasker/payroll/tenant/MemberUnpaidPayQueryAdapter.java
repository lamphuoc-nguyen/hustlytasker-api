package xyz.hustlytasker.payroll.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.util.PayrollAmounts;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.service.MemberUnpaidPayQuery;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Payroll period round A (plan §5, H2) — the payroll side of {@link MemberUnpaidPayQuery}: what a member has not been paid yet in
 * a workspace, period by period (newest first). Read-only, a handful of small queries per period — asked only when someone is
 * about to remove a member.
 * <ul>
 *   <li>OPEN period: the member's Completed tasks there (live figures, archived included — the set a Lock would snapshot) plus
 *       any adjustment item already added for them. No payment can exist in an OPEN period.</li>
 *   <li>LOCKED / CLOSED period without a PAID payroll row for the member: their snapshot items (tasks + adjustments). A PAID
 *       row settles the snapshot; a REVERTED one does not. In either case, plus their Completed tasks of the period that the
 *       snapshot does not hold (owed; Close moves them to an open period — review fix ka-final).</li>
 *   <li>Their Completed tasks without a period (not archived): owed too, in no period yet.</li>
 * </ul>
 * Bonuses are not counted here (they are paid with the base, on the same row).
 */
@Component
@RequiredArgsConstructor
public class MemberUnpaidPayQueryAdapter implements MemberUnpaidPayQuery {

    static final String NO_PERIOD = "NONE";

    private final PayrollPeriodRepository payrollPeriodRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final PayrollRepository payrollRepository;
    private final TaskRepository taskRepository;

    @Override
    public UnpaidPay unpaidPayOf(String workspaceId, String userId) {
        if (workspaceId == null || userId == null) {
            return UnpaidPay.none();
        }
        List<PeriodLine> lines = new ArrayList<>();
        for (PayrollPeriod period : payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(workspaceId)) {
            PeriodLine line = period.getStatus() == PayrollPeriodStatus.OPEN
                    ? openLine(workspaceId, period, userId)
                    : snapshotLine(workspaceId, period, userId);
            if (line != null) {
                lines.add(line);
            }
        }
        List<Task> withoutPeriod = taskRepository
                .findByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalseOrderByCreatedAtDescIdDesc(workspaceId).stream()
                .filter(t -> userId.equals(t.getAssigneeId()) && TaskStatusCatalog.SALARY_COMPLETED.contains(t.getStatus()))
                .toList();
        if (!withoutPeriod.isEmpty()) {
            lines.add(new PeriodLine(null, null, NO_PERIOD, withoutPeriod.size(),
                    PayrollAmounts.clean(withoutPeriod.stream().map(Task::getValue).map(MemberUnpaidPayQueryAdapter::nz)
                            .reduce(BigDecimal.ZERO, BigDecimal::add))));
        }
        if (lines.isEmpty()) {
            return UnpaidPay.none();
        }
        // Amounts as the payroll responses show them: numeric(65,30) without the trailing zeros (155, not 155.000…0).
        return new UnpaidPay(lines.stream().mapToLong(PeriodLine::taskCount).sum(),
                PayrollAmounts.clean(lines.stream().map(PeriodLine::amountVnd).reduce(BigDecimal.ZERO, BigDecimal::add)),
                List.copyOf(lines));
    }

    private PeriodLine openLine(String workspaceId, PayrollPeriod period, String userId) {
        long taskCount = 0;
        BigDecimal amount = BigDecimal.ZERO;
        for (TaskRepository.AssigneeRevenueProjection row : taskRepository.sumValueByAssigneeIdForStatusesInPeriod(
                workspaceId, period.getId(), TaskStatusCatalog.SALARY_COMPLETED)) {
            if (userId.equals(row.getAssigneeId())) {
                taskCount += row.getTaskCount() == null ? 0 : row.getTaskCount();
                amount = amount.add(nz(row.getTotalValue()));
            }
        }
        List<PayrollPeriodItem> adjustments = payrollPeriodItemRepository
                .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, period.getId(), userId)
                .stream().filter(i -> i.getKind() == PayrollPeriodItemKind.ADJUSTMENT).toList();
        for (PayrollPeriodItem item : adjustments) {
            amount = amount.add(nz(item.getValueVnd()));
        }
        return taskCount == 0 && adjustments.isEmpty() ? null : line(period, taskCount, amount);
    }

    private PeriodLine snapshotLine(String workspaceId, PayrollPeriod period, String userId) {
        long taskCount = 0;
        BigDecimal amount = BigDecimal.ZERO;
        boolean any = false;
        if (!payrollRepository.existsByPayrollPeriodIdAndUserIdAndStatus(period.getId(), userId, Payroll.STATUS_PAID)) {
            List<PayrollPeriodItem> items = payrollPeriodItemRepository
                    .findByWorkspaceIdAndPayrollPeriodIdAndAssigneeIdOrderByCreatedAtAscIdAsc(workspaceId, period.getId(), userId);
            taskCount += items.stream().filter(i -> i.getKind() == PayrollPeriodItemKind.TASK).count();
            amount = amount.add(items.stream().map(PayrollPeriodItem::getValueVnd).map(MemberUnpaidPayQueryAdapter::nz)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            any = !items.isEmpty();
        }
        // Review fix (ka-final): their Completed tasks the snapshot does not hold (a legacy snapshot cut at their payment, an
        // editor set after the Lock) are owed whatever this period's PAID row says — Close moves them to an open period.
        PayrollPeriodItemRepository.TaskCountAndValue outside = payrollPeriodItemRepository.sumCompletedTasksOutsideSnapshot(
                workspaceId, period.getId(), userId, TaskStatusCatalog.SALARY_COMPLETED, PayrollPeriodItemKind.TASK);
        if (outside != null && outside.getTaskCount() != null && outside.getTaskCount() > 0) {
            taskCount += outside.getTaskCount();
            amount = amount.add(nz(outside.getTotalValue()));
            any = true;
        }
        return any ? line(period, taskCount, amount) : null;
    }

    private static PeriodLine line(PayrollPeriod period, long taskCount, BigDecimal amount) {
        return new PeriodLine(period.getId(), period.getName(), period.getStatus().name(), taskCount,
                PayrollAmounts.clean(amount));
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
