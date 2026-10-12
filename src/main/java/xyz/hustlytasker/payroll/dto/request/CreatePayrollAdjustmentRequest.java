package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * Body of {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/adjustments} (KE-HOACH-KY-LUONG §2.3,
 * §4.5, §5 H3/H4): an ADJUSTMENT row in an OPEN period — money added to (or, negative, taken from) an editor's pay with a
 * reason, optionally making up for one snapshotted task of an earlier period ({@code sourceItemId}, at most one adjustment
 * each).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreatePayrollAdjustmentRequest {

    @NotBlank(message = "userId không được để trống")
    private String userId;

    /** Dong; may be negative, never zero (1200). */
    @NotNull(message = "amountVnd không được để trống")
    private BigDecimal amountVnd;

    @NotBlank(message = "Cần ghi lý do điều chỉnh")
    @Size(max = 1000, message = "reason tối đa 1000 ký tự")
    private String reason;

    /** Optional: the TASK item (of a LOCKED/CLOSED period of this workspace) this adjustment makes up for. */
    private String sourceItemId;
}
