package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.ClosePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.CreatePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.request.RenamePayrollPeriodRequest;
import xyz.hustlytasker.payroll.dto.response.ClosePayrollPeriodResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodListResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollPeriodResponse;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.1, §4.5) — the periods of a workspace: list, create, rename, delete and Close.
 * Lock/Unlock live in {@link PayrollBonusService}; the period's Salary table, payments and adjustments in the payment/query
 * services.
 */
public interface PayrollPeriodService {

    /** Any member: the periods newest first with quick totals (money only for workspace ADMIN), default and suggested name. */
    PayrollPeriodListResponse listPeriods(String callerUserId, String workspaceId);

    /** New OPEN period; blank name = the suggested one. 1606 name taken (ignoring case). */
    PayrollPeriodResponse createPeriod(String callerUserId, String workspaceId, CreatePayrollPeriodRequest request);

    /** Rename, any status (the name is a label). 1603, 1606. */
    PayrollPeriodResponse renamePeriod(String callerUserId, String workspaceId, String periodId, RenamePayrollPeriodRequest request);

    /** Only an OPEN period with no task, snapshot/adjustment row, payroll, bonus or rank row (1609). */
    void deletePeriod(String callerUserId, String workspaceId, String periodId);

    /**
     * LOCKED -> CLOSED, for good. 1355 OPEN, 1197 already CLOSED; tasks not Completed must go to {@code moveUnfinishedTo}
     * (an OPEN period of the workspace: 1603/1604), else 1605. Lists the editors still unpaid (warning only).
     */
    ClosePayrollPeriodResponse closePeriod(String callerUserId, String workspaceId, String periodId, ClosePayrollPeriodRequest request);
}
