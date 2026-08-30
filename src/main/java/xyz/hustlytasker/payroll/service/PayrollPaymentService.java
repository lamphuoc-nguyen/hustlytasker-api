package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.request.ConfirmPaymentRequest;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;

public interface PayrollPaymentService {

    /** Cluster 3 (msg#30-40) — xác nhận đã chi cho một editor trong cycle hiện tại của workspace. */
    PayrollResponse confirm(String callerUserId, String workspaceId, ConfirmPaymentRequest request);

    /** Cluster 4 (msg#41-47) — hoàn tác một payment đã xác nhận (hard delete, absence = UNPAID). */
    void revert(String callerUserId, String workspaceId, String targetUserId);
}
