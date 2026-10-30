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
 * BE-SAL (owner decision D2, plan §8.3) — {@code GET /api/v1/workspaces/{workspaceId}/payroll/me/items?periodId=}: the rows
 * behind the CALLER's own figures of {@code GET …/payroll/me/pending} — which tasks (and adjustments) make up their pay of one
 * period. The caller is the authenticated user only: there is no user parameter, and every row is the caller's.
 *
 * <ul>
 *   <li>{@code IN_PROGRESS}: the caller's live tasks of the period in {@code TaskStatusCatalog.PENDING_PAY}.</li>
 *   <li>{@code NOT_COUNTED_OVERDUE}: the caller's live tasks of the period in Quá hạn (kept out of pending pay).</li>
 *   <li>{@code APPROVED}: OPEN period — the caller's live Completed tasks and their adjustments ({@code source = LIVE});
 *       LOCKED/CLOSED — the caller's snapshot rows, tasks and adjustments ({@code source = SNAPSHOT}).</li>
 * </ul>
 *
 * <p>The sum of each bucket equals the matching {@code me/pending} figure ({@code pendingRevenue},
 * {@code overdueExcludedRevenue}, and {@code approvedRevenue} while {@link #paid} is false — once paid, {@code me/pending}
 * reports 0 approved while these rows still list what was paid). The only money field is {@link Item#valueVnd}, the
 * caller's own pay: never a client price, revenue, profit or exchange rate, never another person's figure.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MyPayItemsResponse {

    public static final String SOURCE_LIVE = "LIVE";
    public static final String SOURCE_SNAPSHOT = "SNAPSHOT";

    public static final String KIND_TASK = "TASK";
    public static final String KIND_ADJUSTMENT = "ADJUSTMENT";

    public static final String BUCKET_IN_PROGRESS = "IN_PROGRESS";
    public static final String BUCKET_NOT_COUNTED_OVERDUE = "NOT_COUNTED_OVERDUE";
    public static final String BUCKET_APPROVED = "APPROVED";

    private String workspaceId;
    /** Null when the workspace has no OPEN period and none was asked for (then {@link #items} is empty). */
    private String payrollPeriodId;
    private String periodName;
    /** OPEN, LOCKED or CLOSED; null when no period. */
    private String periodStatus;
    /** Where the APPROVED rows come from: LIVE (OPEN period, or no period) or SNAPSHOT (LOCKED/CLOSED). */
    private String source;
    /** The caller has a PAID payment in this period. */
    private Boolean paid;
    /** The caller's payout currency in this workspace (VND by default) — a label; amounts stay in dong. */
    private String payoutCurrency;
    /** IN_PROGRESS first, then NOT_COUNTED_OVERDUE, then APPROVED (tasks by deadline, then adjustments). */
    private List<Item> items;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Item {
        /** TASK or ADJUSTMENT. */
        private String kind;
        /** The task; for an adjustment, the task it was made for (null when not tied to one). */
        private String taskId;
        private String title;
        /**
         * The status string (e.g. "Hoàn tất"): the live task's for a live row; "Hoàn tất" for a snapshot task row (what the
         * Lock paid, whatever the task became since); null for an adjustment.
         */
        private String status;
        /** IN_PROGRESS, NOT_COUNTED_OVERDUE or APPROVED. */
        private String bucket;
        private String brandName;
        private String projectName;
        /** The caller's own pay for this row, in dong (an adjustment may be negative). */
        private BigDecimal valueVnd;
        /** An adjustment's reason; null for a task. */
        private String reason;
        /** The live task's deadline — V108: the due moment, ISO-8601 with Z; null when none or the task is gone. */
        private java.time.Instant deadline;
        /** V108 — the deadline is the whole day {@code deadlineDate} in {@code deadlineTimeZone}. */
        private boolean deadlineAllDay;
        /** V108 — IANA zone the deadline was set in; null when there is none. */
        private String deadlineTimeZone;
    }
}
