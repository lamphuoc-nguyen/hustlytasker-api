package xyz.hustlytasker.payroll.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollAdjustmentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodItemResponse;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.service.PayrollAdjustmentService;
import xyz.hustlytasker.payroll.util.PayrollAccessGuard;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.TreeSet;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.same;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3 "Adjustment", §5 H3/H4) — the only way money moves into a period other than
 * through its tasks: an ADJUSTMENT row (amount + reason) in an OPEN period, counted in the editor's computed base when the
 * period is paid. Never automatic: the discrepancies list only shows what changed after a Lock.
 *
 * <ul>
 *   <li>Target period OPEN (1604), under its advisory lock (payments, Lock and Unlock of that period wait) — and, with a
 *       {@code sourceItemId}, under the source item's period's lock too (id order), so that period's Unlock waits.</li>
 *   <li>{@code sourceItemId}: a TASK row of this workspace (generic 404 for unknown/foreign, 400 for an adjustment row). One
 *       adjustment per source item, ever (H4, "PayrollPeriodItem_sourceItemId_adjustment_key"): the same one again returns the
 *       stored row (a retry); another one -> 1594, like a second payment — remove the first (while its period is OPEN) to
 *       record a different one. The unique index is the guard across target periods (two OPEN periods = two locks).</li>
 *   <li>The editor: a member of the workspace, or the source item's assignee (a removed editor is still made up to, H2) —
 *       1117 otherwise.</li>
 * </ul>
 * Create is audited best-effort (the row is its own trace); delete removes the row, so its audit is bare inside the
 * transaction (P7 F1 (a)+(b)): no audit row, no delete.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayrollAdjustmentServiceImpl implements PayrollAdjustmentService {

    private final PayrollAccessGuard accessGuard;
    private final PayrollPeriodItemRepository payrollPeriodItemRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final AuditLogService auditLogService;

    @Override
    @Transactional
    public PayrollPeriodItemResponse createAdjustment(String callerUserId, String workspaceId, String periodId,
                                                      CreatePayrollAdjustmentRequest request) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        String userId = trimmed(request.getUserId());
        String reason = trimmed(request.getReason());
        BigDecimal amount = request.getAmountVnd();
        if (userId == null || reason == null || amount == null) {
            throw new AppException(ErrorCode.BAD_REQUEST);
        }
        if (amount.signum() == 0) {
            throw new AppException(ErrorCode.PAYROLL_AMOUNT_INVALID);
        }

        // Review fix (ka-final): the adjustment depends on TWO periods — the target (OPEN, the payments that will count it) and
        // the source item's period, whose Unlock deletes that item. Hold both, exclusive, in id order (Close's order), so an
        // Unlock of the source period and this insert never interleave (before: a 500 from the Unlock's delete, or a wrong
        // 1594 for this insert). The source's period is read without loading the row (no stale copy in the persistence
        // context); the row itself is read under the locks.
        String sourceItemId = trimmed(request.getSourceItemId());
        TreeSet<String> held = new TreeSet<>();
        held.add(periodId);
        if (sourceItemId != null) {
            payrollPeriodItemRepository.findPayrollPeriodIdOfItem(sourceItemId, workspaceId).ifPresent(held::add);
        }
        held.forEach(accessGuard::lockPeriod);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() != PayrollPeriodStatus.OPEN) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        }

        PayrollPeriodItem source = null;
        if (sourceItemId != null) {
            source = payrollPeriodItemRepository.findById(sourceItemId)
                    .filter(item -> workspaceId.equals(item.getWorkspaceId()))
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));
            if (source.getKind() != PayrollPeriodItemKind.TASK) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
            Optional<PayrollPeriodItem> existing = payrollPeriodItemRepository
                    .findBySourceItemIdAndKind(sourceItemId, PayrollPeriodItemKind.ADJUSTMENT);
            if (existing.isPresent()) {
                PayrollPeriodItem made = existing.get();
                if (periodId.equals(made.getPayrollPeriodId()) && userId.equals(made.getAssigneeId())
                        && same(amount, made.getValueVnd()) && reason.equals(made.getReason())) {
                    return PayrollPeriodItemResponse.fromEntity(made, period.getName());
                }
                throw new AppException(ErrorCode.PAYROLL_ALREADY_PAID);
            }
        }

        boolean recipientKnown = workspaceMemberRepository.existsByUserIdAndWorkspaceId(userId, workspaceId)
                || (source != null && userId.equals(source.getAssigneeId()));
        if (!recipientKnown) {
            throw new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        }

        PayrollPeriodItem.PayrollPeriodItemBuilder row = PayrollPeriodItem.builder()
                .payrollPeriodId(periodId)
                .workspaceId(workspaceId)
                .kind(PayrollPeriodItemKind.ADJUSTMENT)
                .assigneeId(userId)
                .valueVnd(amount)
                .reason(reason)
                .sourceItemId(source != null ? source.getId() : null)
                .createdById(callerUserId);
        if (source != null) {
            // What the make-up is for, as the source row names it (title and folder path at its Lock).
            row.title(source.getTitle())
                    .clientId(source.getClientId())
                    .clientName(source.getClientName())
                    .brandName(source.getBrandName())
                    .projectName(source.getProjectName())
                    .projectFolderId(source.getProjectFolderId())
                    .projectFolderName(source.getProjectFolderName());
        }
        PayrollPeriodItem saved;
        try {
            saved = payrollPeriodItemRepository.saveAndFlush(row.build());
        } catch (DataIntegrityViolationException e) {
            // H4 across target periods: another adjustment against this source item committed first.
            throw new AppException(ErrorCode.PAYROLL_ALREADY_PAID);
        }

        try {
            auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                    "payroll.adjustment_created", "PayrollPeriodItem", saved.getId());
        } catch (RuntimeException e) {
            log.warn("payroll.adjustment.audit_write_failed action=created", e);
        }
        return PayrollPeriodItemResponse.fromEntity(saved, period.getName());
    }

    @Override
    @Transactional
    public void deleteAdjustment(String callerUserId, String workspaceId, String periodId, String itemId) {
        Workspace workspace = accessGuard.requireWriter(callerUserId, workspaceId);
        accessGuard.lockPeriod(periodId);
        PayrollPeriod period = accessGuard.loadPeriod(workspaceId, periodId);
        if (period.getStatus() != PayrollPeriodStatus.OPEN) {
            throw new AppException(ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        }
        PayrollPeriodItem item = payrollPeriodItemRepository.findById(itemId != null ? itemId : "")
                .filter(row -> workspaceId.equals(row.getWorkspaceId()) && periodId.equals(row.getPayrollPeriodId())
                        && row.getKind() == PayrollPeriodItemKind.ADJUSTMENT)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));

        payrollPeriodItemRepository.delete(item);
        payrollPeriodItemRepository.flush();
        // P7 F1 (a)+(b): the row is gone and this method is @Transactional — the audit row is the only trace, so it is bare:
        // when it fails, the delete rolls back.
        auditLogService.record(workspaceId, workspace.getProfileId(), callerUserId,
                "payroll.adjustment_deleted", "PayrollPeriodItem", item.getId());
    }

    private static String trimmed(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
