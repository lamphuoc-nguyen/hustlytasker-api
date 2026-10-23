package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.MyPayItemsResponse;
import xyz.hustlytasker.payroll.dto.response.MyPendingPayResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollDiscrepanciesResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodDetailResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;

import java.util.List;

/** Payroll period round A (KE-HOACH-KY-LUONG §4.5) — the reads of the Salary page and of "My pay". */
public interface PayrollQueryService {

    /**
     * The Salary page of one period — Profile ADMIN (failures normalised to 1103), {@code PAYROLL_FULL}; 1603 for an unknown
     * or foreign period. OPEN: live figures from the period's tasks. LOCKED/CLOSED: the snapshot; recipients from it, not
     * from the current membership.
     */
    PayrollPeriodDetailResponse getPeriodDetail(String callerUserId, String workspaceId, String periodId);

    /** "Changes after lock": snapshotted tasks whose live task changed. Same guard as {@link #getPeriodDetail}. */
    PayrollDiscrepanciesResponse getDiscrepancies(String callerUserId, String workspaceId, String periodId);

    /**
     * The caller's own payments on every workspace (PAID and REVERTED), newest first. No admin right needed: the id comes from
     * the security context, so a caller only ever reads their own rows.
     */
    List<PayrollResponse> getMyPayrollHistory(String callerUserId);

    /**
     * The caller's own pay in one period of {@code workspaceId} (default: the newest OPEN period). Any member; a stranger and a
     * random id get the same 1103; another workspace's period id -> 1603.
     */
    MyPendingPayResponse getMyPendingPay(String callerUserId, String workspaceId, String periodId);

    /**
     * BE-SAL (D2, plan §8.3) — the rows behind {@link #getMyPendingPay}: the caller's own tasks and adjustments of one period
     * (same default period, same guard: member, {@code PAYROLL_FULL}, 1603 for an unknown or foreign period). No user
     * parameter: every row is the authenticated caller's, and the only amount is their own pay.
     */
    MyPayItemsResponse getMyPayItems(String callerUserId, String workspaceId, String periodId);
}
