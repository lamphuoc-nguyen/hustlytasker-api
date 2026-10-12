package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code GET /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/discrepancies} — "Changes after lock" (Q2=A,
 * KE-HOACH-KY-LUONG §2.3, §4.5): every task snapshotted at Lock whose live task no longer matches the snapshot. Nothing is
 * paid or taken back automatically; the admin may add an Adjustment to an OPEN period ({@code sourceItemId} = {@code itemId}).
 * An OPEN period has no snapshot, so its list is empty.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollDiscrepanciesResponse {

    private String payrollPeriodId;
    private String periodName;
    /** OPEN, LOCKED or CLOSED. */
    private String periodStatus;
    private Integer count;
    private List<Discrepancy> discrepancies;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Discrepancy {
        /** The snapshot row (TASK item) — what an adjustment's sourceItemId points at. */
        private String itemId;
        private String taskId;
        private String title;
        /** One or more of VALUE_CHANGED, NOT_COMPLETED, ASSIGNEE_CHANGED, TASK_DELETED, PERIOD_CHANGED. */
        private List<String> kinds;

        // The snapshot (what the period pays).
        private String assigneeId;
        private String assigneeName;
        private BigDecimal itemValueVnd;
        private LocalDateTime itemCompletedAt;
        private String brandName;
        private String projectName;
        private String projectFolderName;
        private Boolean reconstructed;

        // The task now (all null when it was deleted).
        private Boolean taskExists;
        private String liveStatus;
        private Boolean liveCompleted;
        private String liveAssigneeId;
        private String liveAssigneeName;
        private BigDecimal liveValue;
        private String livePayrollPeriodId;

        /**
         * A hint, never applied: what the snapshot's assignee would get now minus what the period pays them — the live value
         * when the task is still Completed with the same assignee, else 0 — minus {@code itemValueVnd}.
         */
        private BigDecimal deltaVnd;

        /** The adjustment already made against this item (any period), or null. */
        private PayrollPeriodItemResponse adjustment;
    }
}
