package xyz.hustlytasker.payroll.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body of {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/close} (plan §2.1, §4.5): the admin ticks
 * "I have reviewed…" ({@code reviewed} must be true) and, when the period holds tasks its snapshot does not pay (not
 * Completed, or Completed with an editor but not snapshotted — {@code PayrollCloseRule}), names an OPEN period of the same
 * workspace to move them to ({@code moveUnfinishedTo}; without it such a Close is refused with 1605). Cancelled tasks need
 * no target: Close detaches them.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ClosePayrollPeriodRequest {

    @NotNull(message = "Cần xác nhận đã xem lại kỳ lương trước khi đóng")
    @AssertTrue(message = "Cần xác nhận đã xem lại kỳ lương trước khi đóng")
    private Boolean reviewed;

    /** An OPEN period of the same workspace (1603 unknown/foreign, 1604 not OPEN); ignored when nothing needs moving. */
    private String moveUnfinishedTo;
}
