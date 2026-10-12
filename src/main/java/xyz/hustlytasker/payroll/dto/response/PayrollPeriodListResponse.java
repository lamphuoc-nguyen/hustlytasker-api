package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * {@code GET /api/v1/workspaces/{workspaceId}/payroll/periods} (payroll period round A): the workspace's periods, newest first
 * (createdAt, then id), plus what the "New period" form and the task Period field need.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodListResponse {

    private List<PayrollPeriodResponse> periods;
    /** The newest OPEN period — the default of new tasks (plan §4.4); null when the workspace has no OPEN period. */
    private String defaultPeriodId;
    /** Suggested name of a new period: the month after the newest period's month, English ("November 2026"), not taken. */
    private String suggestedName;
    /** Tasks of the workspace without a period (archived excluded). Null for callers who are not workspace ADMIN. */
    private Long tasksWithoutPeriodCount;
}
