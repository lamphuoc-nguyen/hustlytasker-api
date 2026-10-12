package xyz.hustlytasker.payroll.tenant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.util.PayrollPeriodNames;
import xyz.hustlytasker.tenant.service.WorkspaceCreatedHook;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.EnumSet;

/**
 * Payroll period round A (plan §2.2 "New task defaults to the newest open period", §5 "missed tasks"; review fix ka-final) —
 * a new workspace starts with one OPEN payroll period, named after the current month in English ("October 2026", the
 * suggestion rule of {@link PayrollPeriodNames}), opened by the workspace's creator. Without it every task of a workspace
 * created after the deploy (V80 only gave the existing ones a period) landed in "Tasks without a period" — unpaid and
 * unbilled until an admin created a period and moved them. The admin renames or adds periods as usual.
 *
 * <p>Runs inside the workspace's creating transaction (the workspace row is not committed yet). No AuditLog row on purpose:
 * {@code AuditLogService.record} writes in its own transaction (REQUIRES_NEW) and its FK to the uncommitted workspace would
 * wait on this very transaction. The period's {@code openedAt}/{@code openedById} and the workspace-creation log are the trace.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FirstPayrollPeriodOpener implements WorkspaceCreatedHook {

    private final PayrollPeriodRepository payrollPeriodRepository;
    private final Clock clock;

    @Override
    public void workspaceCreated(String workspaceId, String profileId, String creatorUserId) {
        if (workspaceId == null || payrollPeriodRepository
                .findFirstByWorkspaceIdAndStatusInOrderByCreatedAtDescIdDesc(workspaceId, EnumSet.of(PayrollPeriodStatus.OPEN))
                .isPresent()) {
            return;
        }
        String name = PayrollPeriodNames.monthName(YearMonth.now(clock));
        PayrollPeriod saved = payrollPeriodRepository.saveAndFlush(PayrollPeriod.builder()
                .workspaceId(workspaceId)
                .profileId(profileId)
                .name(name)
                .status(PayrollPeriodStatus.OPEN)
                .openedAt(LocalDateTime.now(clock))
                .openedById(creatorUserId)
                .build());
        log.info("payroll.period.first_opened workspace={} period={} name={}", workspaceId, saved.getId(), name);
    }
}
