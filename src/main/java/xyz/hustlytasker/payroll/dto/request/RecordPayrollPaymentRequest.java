package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Body of {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/payments} (KE-HOACH-KY-LUONG §2.3, §4.5;
 * Q1=B, Q4=B). Replaces {@code ConfirmPaymentRequest}: the client no longer sends base, bonus, total or payout — the server
 * computes all of them from the period's snapshot.
 *
 * <ul>
 *   <li>{@code userId}: the editor to pay — an assignee of the period's snapshot (or holder of an adjustment / a bonus in it).
 *       Not required to still be a member of the workspace (plan §5 H2).</li>
 *   <li>{@code baseOverride} (optional): the base the admin records instead of the computed one (dong, not negative). Absent =
 *       the computed base.</li>
 *   <li>{@code overrideReason}: required (non-blank) when {@code baseOverride} differs from the computed base, else 1607.</li>
 * </ul>
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RecordPayrollPaymentRequest {

    @NotBlank(message = "userId không được để trống")
    private String userId;

    @DecimalMin(value = "0", message = "baseOverride không được âm")
    private BigDecimal baseOverride;

    @Size(max = 1000, message = "overrideReason tối đa 1000 ký tự")
    private String overrideReason;
}
