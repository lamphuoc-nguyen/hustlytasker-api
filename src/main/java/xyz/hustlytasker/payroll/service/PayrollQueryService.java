package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;
import xyz.hustlytasker.payroll.dto.response.PayrollResponse;

import java.util.List;

public interface PayrollQueryService {

    /** Cluster 1 (msg#1-7) — cổng vào duy nhất, guard bằng profile-admin (D9), không phải workspace-admin. */
    PayrollDataResponse getPayrollData(String callerUserId, String workspaceId);

    /**
     * Các khoản lương đã xác nhận chi cho CHÍNH người gọi, mọi workspace, mới nhất trước. Không cần quyền admin:
     * {@code callerUserId} lấy từ security context, nên người gọi chỉ đọc được dòng của chính mình.
     */
    List<PayrollResponse> getMyPayrollHistory(String callerUserId);
}
