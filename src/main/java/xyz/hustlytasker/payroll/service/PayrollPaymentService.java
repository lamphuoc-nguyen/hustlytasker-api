package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayoutCurrencyResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;

public interface PayrollPaymentService {

    /**
     * Cluster 3 (msg#30-40) — xác nhận đã chi cho một editor trong cycle hiện tại của workspace. Chỉ khi cycle đã
     * khoá ({@code PAYROLL_CYCLE_NOT_LOCKED}); bonus phải khớp MonthlyBonus đã tính ({@code PAYROLL_BONUS_MISMATCH}).
     */
    PayrollResponse confirm(String callerUserId, String workspaceId, ConfirmPaymentRequest request);

    /** Cluster 4 (msg#41-47) — hoàn tác một payment đã xác nhận (hard delete, absence = UNPAID), khoá hay chưa đều được. */
    void revert(String callerUserId, String workspaceId, String targetUserId);

    /**
     * V65 — chọn tiền nhận lương của một thành viên trong workspace này. Khoá hay chưa đều được: khoản đã chi giữ
     * nguyên đơn vị và tỉ giá lúc chi, chỉ các con số chưa chi đổi theo.
     */
    PayoutCurrencyResponse setPayoutCurrency(String callerUserId, String workspaceId, String targetUserId,
                                             String currency);
}
