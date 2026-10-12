package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Body of {@code PATCH /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}} — any status; the name is a label. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RenamePayrollPeriodRequest {

    @NotBlank(message = "Tên kỳ lương không được để trống")
    @Size(max = 100, message = "Tên kỳ lương tối đa 100 ký tự")
    private String name;
}
