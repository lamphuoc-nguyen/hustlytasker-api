package xyz.hustlytasker.payroll.service;

import xyz.hustlytasker.payroll.dto.response.PayrollDataResponse;

public interface PayrollQueryService {

    /** Cluster 1 (msg#1-7) — cổng vào duy nhất, guard bằng profile-admin (D9), không phải workspace-admin. */
    PayrollDataResponse getPayrollData(String callerUserId, String workspaceId);
}
