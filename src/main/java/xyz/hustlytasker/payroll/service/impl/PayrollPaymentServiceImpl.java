package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.repository.PayrollLockRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.payroll.service.PayrollPaymentService;
import xyz.hustlytasker.payroll.util.PayrollCycleResolver;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;

/** Cluster 3 (msg#30-40, confirm) + Cluster 4 (msg#41-47, revert). */
@Service
@RequiredArgsConstructor
public class PayrollPaymentServiceImpl implements PayrollPaymentService {

    private final WorkspaceAccessService workspaceAccessService;
    private final PayrollCycleResolver payrollCycleResolver;
    private final PayrollRepository payrollRepository;
    private final PayrollLockRepository payrollLockRepository;
    private final AuditLogService auditLogService;
    private final Clock clock;

    @Override
    @Transactional
    public PayrollResponse confirm(String callerUserId, String workspaceId, ConfirmPaymentRequest request) {
        // msg#32-34
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        // msg#35
        Workspace workspace = payrollCycleResolver.loadActiveWorkspace(workspaceId);
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#36 — "phải unlock qua Hoàn tác bonus trước".
        requireCycleNotLocked(cycle, workspaceId);

        // msg#37 — D4: the only cross-field money validation in the whole feature.
        if (request.getTotalAmount().compareTo(request.getBaseSalary().add(request.getBonus())) != 0) {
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
        payroll.setStatus(Payroll.STATUS_PAID);
        payroll.setPaidAt(now);
        payroll = payrollRepository.save(payroll);

        // msg#39 — renamed away from the diagram's "payroll.locked" (D3 sub-finding: this doesn't touch
        // PayrollLock at all).
        auditLogService.record(workspaceId, callerUserId, "payroll.payment_confirmed", "Payroll", payroll.getId());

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
        PayrollCycleResolver.Cycle cycle = payrollCycleResolver.resolveCycle(workspace);

        // msg#44 — "chống gian lận inflate bonus".
        requireCycleNotLocked(cycle, workspaceId);

        // msg#45
        Payroll payroll = payrollRepository
                .findByUserIdAndMonthAndYearAndWorkspaceId(targetUserId, cycle.month(), cycle.year(), workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PAYROLL_PAYMENT_NOT_FOUND));

        // msg#46 — hard delete, absence = UNPAID (state diagram §4).
        String payrollId = payroll.getId();
        payrollRepository.delete(payroll);

        // msg#46 audit — renamed away from the diagram's "payroll.unlocked" (same D3 sub-finding as confirm).
        auditLogService.record(workspaceId, callerUserId, "payroll.payment_reverted", "Payroll", payrollId);
    }

    private void requireCycleNotLocked(PayrollCycleResolver.Cycle cycle, String workspaceId) {
        payrollLockRepository.findByMonthAndYearAndWorkspaceId(cycle.month(), cycle.year(), workspaceId)
                .filter(lock -> Boolean.TRUE.equals(lock.getIsLocked()))
                .ifPresent(lock -> {
                    throw new AppException(ErrorCode.PAYROLL_CYCLE_LOCKED);
                });
    }
}
