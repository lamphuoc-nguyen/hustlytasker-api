package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.MonthlyBonusResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollLockStatusResponse;

import java.util.List;

public interface PayrollBonusService {

    /** Cluster 2 (msg#8-29) — tính thưởng + khoá sổ. Bị chặn ({@code PAYROLL_HAS_PAYMENTS}) khi cycle còn payment. */
    List<MonthlyBonusResponse> calculate(String callerUserId, String workspaceId);

    /**
     * Cluster 5 (msg#48-54) — hoàn tác bonus, đồng thời MỞ khoá sổ (xoá PayrollLock). Bị chặn
     * ({@code PAYROLL_HAS_PAYMENTS}) khi cycle còn payment — hoàn tác các payment trước.
     */
    void revert(String callerUserId, String workspaceId);

    /** {@code BonusActions.getPayrollLockStatus(workspaceId)} — cùng guard cấp workspace với calculate/revert. */
    PayrollLockStatusResponse getLockStatus(String callerUserId, String workspaceId);
}
