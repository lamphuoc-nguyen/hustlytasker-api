package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.RecordPayrollPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.5) — payments of one period. Every write: workspace ADMIN + Profile ADMIN +
 * plan write allowed + {@code PAYROLL_FULL}, then the period's advisory lock.
 */
public interface PayrollPaymentService {

    /**
     * Record payment (Q1=B, Q4=B): the period must be LOCKED or CLOSED (1355). The server computes the base (Σ TASK +
     * ADJUSTMENT items of the editor), takes the bonus from {@code MonthlyBonus}, converts the dong total at today's rate into
     * the editor's payout currency and records a PAID row. A base override that differs from the computed base needs a reason
     * (1607). The same figures again return the stored row (no write, no audit); other figures while PAID -> 1594; after a
     * revert a new PAID row is written. The editor must be in the period's snapshot (1199 otherwise), not a current member.
     */
    PayrollResponse recordPayment(String callerUserId, String workspaceId, String periodId, RecordPayrollPaymentRequest request);

    /**
     * Revert payment (Q5=A): the PAID row becomes REVERTED with who, when and {@code reason}; nothing is deleted. Allowed in
     * a LOCKED and in a CLOSED period. No PAID row -> 1201.
     */
    PayrollResponse revertPayment(String callerUserId, String workspaceId, String periodId, String targetUserId, String reason);

    /**
     * V65 — chọn tiền nhận lương của một thành viên trong workspace này. Khoá hay chưa đều được: khoản đã chi giữ
     * nguyên đơn vị và tỉ giá lúc chi, chỉ các con số chưa chi đổi theo.
     */
    PayoutCurrencyResponse setPayoutCurrency(String callerUserId, String workspaceId, String targetUserId,
                                             String currency);
}
