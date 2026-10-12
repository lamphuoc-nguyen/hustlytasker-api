package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

/**
 * DELETE /workspaces/{workspaceId}/members/{userId} — the member was removed; {@code unpaidPay} is the payroll period round A
 * warning (plan §5, H2): what they had not been paid yet when they were removed ({@code hasUnpaidPay} false = nothing owed).
 */
@Data
@Builder
public class RemoveMemberResponse {
    private String userId;
    private boolean removed;
    private MemberUnpaidPayResponse unpaidPay;
}
