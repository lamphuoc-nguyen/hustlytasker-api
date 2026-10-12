package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body of {@code DELETE /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/payments/{userId}} (Q5=A): the payment
 * row stays, marked REVERTED with who, when and this reason.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RevertPayrollPaymentRequest {

    @NotBlank(message = "Cần ghi lý do hoàn tác thanh toán")
    @Size(max = 1000, message = "reason tối đa 1000 ký tự")
    private String reason;
}
