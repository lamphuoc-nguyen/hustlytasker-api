package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent;
import xyz.hustlytasker.tenant.service.WorkspaceHardDeleteGuard;

import java.util.Optional;

/**
 * F13 §0/§5 — closes the F02 debt: {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} has always
 * caught {@code DataIntegrityViolationException} per workspace with a comment naming {@code Payroll}
 * explicitly and deferring to "module tương ứng xử lý". This is that module.
 *
 * <p>{@code Payroll}/{@code MonthlyBonus}/{@code PayrollLock} all carry {@code workspaceId} FKs with
 * {@code ON DELETE RESTRICT} — the hard-delete cron cannot remove a workspace that still has any of
 * these rows.
 *
 * <p><b>Deliberately NOT {@code @Transactional}</b> — same reasoning as
 * {@code TaskEventListener.onWorkspaceHardDeleted}: {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces}
 * publishes this event, then deletes the workspace in its own transaction ({@code WorkspaceHardDeleteWorker}). Each bulk
 * delete below commits on its own, so the FK-RESTRICT rows are gone BEFORE the workspace delete statement runs.
 *
 * <p><b>Payroll period round A (V80-V83, plan §4.4).</b>
 * <ul>
 *   <li><b>Paid history is kept.</b> A workspace with a PAID {@code Payroll} row (of a period, or a legacy row without one)
 *       is NOT hard-deleted: {@link #hardDeleteRefusal} answers the cron's {@link WorkspaceHardDeleteGuard} question before the
 *       cleanup event is published, so no listener (task, finance, this one) touches anything; the workspace stays
 *       SOFT_DELETED and the cron logs the refusal each night. Should the event arrive anyway (a caller that skipped the
 *       guard), this listener deletes nothing and the {@code Payroll} FK (RESTRICT) makes the workspace delete fail — the
 *       paid rows survive either way.</li>
 *   <li><b>Order otherwise:</b> {@code PayrollPeriod} (FK RESTRICT to Workspace) is referenced with RESTRICT by {@code Task},
 *       {@code Payroll}, {@code MonthlyBonus}, {@code MonthlyRank} and {@code PayrollPeriodItem}: items (one statement, the
 *       adjustment self-FK is checked at its end), payroll rows, bonuses, ranks, the legacy {@code PayrollLock} rows, the
 *       tasks let go of their period (the ones {@code TaskEventListener} could not delete, whichever listener runs first),
 *       then the periods.</li>
 *   <li>{@code BonusTier} belongs to the PROFILE (FK to Profile, ON DELETE CASCADE), shared by all its workspaces: a
 *       workspace's hard delete leaves it alone.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayrollWorkspaceEventListener implements WorkspaceHardDeleteGuard {

    private final PayrollRepository payrollRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final MonthlyRankRepository monthlyRankRepository;
    private final PayrollPeriodRepository payrollPeriodRepository;
    private final TaskRepository taskRepository;

    /** Plan §4.4: a workspace that paid someone keeps its payroll history — no hard delete. */
    @Override
    public Optional<String> hardDeleteRefusal(String workspaceId) {
        if (workspaceId != null && payrollRepository.existsByWorkspaceIdAndStatus(workspaceId, Payroll.STATUS_PAID)) {
            return Optional.of("payroll history: the workspace has PAID payroll rows (kept on purpose)");
        }
        return Optional.empty();
    }

    @EventListener
    public void onWorkspaceHardDeleted(WorkspaceHardDeletedEvent event) {
        String workspaceId = event.getWorkspaceId();
        if (hardDeleteRefusal(workspaceId).isPresent()) {
            log.warn("[EVENT] Payroll rows of workspace {} kept: it has PAID payroll (the hard delete will be refused)", workspaceId);
            return;
        }
        log.info("[EVENT] Cleaning payroll rows for hard-deleted workspace {}", workspaceId);

        payrollPeriodItemRepository.deleteByWorkspaceId(workspaceId);
        payrollRepository.deleteByWorkspaceId(workspaceId);
        monthlyBonusRepository.deleteByWorkspaceId(workspaceId);
        monthlyRankRepository.deleteByWorkspaceId(workspaceId);
        payrollLockRepository.deleteByWorkspaceId(workspaceId);
        taskRepository.detachPayrollPeriodsByWorkspaceId(workspaceId);
        payrollPeriodRepository.deleteByWorkspaceId(workspaceId);

        log.info("[EVENT] Payroll rows and periods cleared for workspace {}", workspaceId);
    }
}
