package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.CreatePayrollAdjustmentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodItemResponse;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.3, §4.5, §5 H3/H4) — adjustments: money added to or taken from an editor's
 * pay in an OPEN period, with a reason, optionally making up for one snapshotted task of an earlier period.
 */
public interface PayrollAdjustmentService {

    /**
     * Target period OPEN (1604). Amount non-zero (1200), may be negative. With {@code sourceItemId}: a TASK item of this
     * workspace (404 otherwise); at most one adjustment per source item — the same adjustment again returns the stored row, any
     * other one -> 1594 (delete the first one to replace it). The editor is a member of the workspace or the source item's
     * assignee (1117 otherwise).
     */
    PayrollPeriodItemResponse createAdjustment(String callerUserId, String workspaceId, String periodId,
                                               CreatePayrollAdjustmentRequest request);

    /** Removes an adjustment while its period is still OPEN (1604 otherwise; unknown item -> 404). Audited. */
    void deleteAdjustment(String callerUserId, String workspaceId, String periodId, String itemId);
}
