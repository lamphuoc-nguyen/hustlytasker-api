package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.payroll.repository.MonthlyBonusRepository;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent;

/**
 * F13 §0/§5 — closes the F02 debt: {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} has always
 * caught {@code DataIntegrityViolationException} per workspace with a comment naming {@code Payroll}
 * explicitly and deferring to "module tương ứng xử lý". This is that module.
 *
 * <p>{@code Payroll}/{@code MonthlyBonus}/{@code PayrollLock} all carry {@code workspaceId} FKs with
 * {@code ON DELETE RESTRICT} — the hard-delete cron cannot remove a workspace that still has any of
 * these rows. {@code MonthlyRank}'s FK is {@code ON DELETE CASCADE} instead (§0 schema-facts table), so
 * it needs no explicit cleanup here — the DB removes it automatically when {@code Workspace} is deleted,
 * right after this listener returns.
 *
 * <p><b>Deliberately NOT {@code @Transactional}</b> — same reasoning as
 * {@code TaskEventListener.onWorkspaceHardDeleted}: {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces}
 * publishes this event, then immediately calls {@code workspaceRepository.delete(workspace)} in the SAME
 * calling transaction context. Each {@code deleteByWorkspaceId} below commits on its own
 * ({@code SimpleJpaRepository}, no surrounding transaction here) so the FK-RESTRICT rows are gone
 * BEFORE the workspace delete statement runs, rather than being queued inside one transaction that
 * would only flush at commit time (after the workspace delete has already been attempted).
 *
 * <p>Unlike {@code TaskEventListener}, no per-row {@code try/catch} is needed: nothing has an
 * {@code ON DELETE RESTRICT} FK pointing INTO {@code Payroll}/{@code MonthlyBonus}/{@code PayrollLock}
 * (the one FK that does point at one of these — {@code MonthlyRank.payrollLockId -> PayrollLock}  — is
 * {@code ON DELETE SET NULL}, not {@code RESTRICT}), so a bulk delete cannot be blocked the way a single
 * {@code Task} row could be blocked by a {@code Rating}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PayrollWorkspaceEventListener {

    private final PayrollRepository payrollRepository;
    private final MonthlyBonusRepository monthlyBonusRepository;
    private final PayrollLockRepository payrollLockRepository;

    @EventListener
    public void onWorkspaceHardDeleted(WorkspaceHardDeletedEvent event) {
        String workspaceId = event.getWorkspaceId();
        log.info("[EVENT] Cleaning payroll rows for hard-deleted workspace {}", workspaceId);

        payrollRepository.deleteByWorkspaceId(workspaceId);
        monthlyBonusRepository.deleteByWorkspaceId(workspaceId);
        payrollLockRepository.deleteByWorkspaceId(workspaceId);

        log.info("[EVENT] Payroll rows cleared for workspace {} (MonthlyRank cascades automatically)", workspaceId);
    }
}
