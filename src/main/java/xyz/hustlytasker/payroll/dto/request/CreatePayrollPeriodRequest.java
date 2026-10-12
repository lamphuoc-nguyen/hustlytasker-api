package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body of {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods} (payroll period round A). {@code name} is trimmed;
 * empty or absent = the suggested name (the month after the newest period's month, in English — "November 2026").
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreatePayrollPeriodRequest {

    @Size(max = 100, message = "Tên kỳ lương tối đa 100 ký tự")
    private String name;
}
