package xyz.hustlytasker.task.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

// Payroll period round A (KE-HOACH-KY-LUONG §4.4) — POST /workspaces/{ws}/tasks/bulk/period, the bulk bar's "Move to period" and
// the Salary page's "assign a period" for tasks without one. Same shape as bulk/folder. payrollPeriodId is required: a period
// is never cleared from a task.
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BulkTaskPeriodRequest {

    @NotEmpty(message = "Cần ít nhất 1 task")
    @Size(max = BulkTaskItem.MAX_ITEMS, message = "Tối đa 200 task mỗi lượt")
    @Valid
    private List<BulkTaskItem> items;

    @NotBlank(message = "payrollPeriodId không được để trống")
    private String payrollPeriodId;
}
