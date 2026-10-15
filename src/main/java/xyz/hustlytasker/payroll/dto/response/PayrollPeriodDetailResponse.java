package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code GET /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}} — the Salary page of one payroll period
 * (KE-HOACH-KY-LUONG §2.3, §4.5). Replaces the cycle page {@code PayrollDataResponse}.
 *
 * <p>{@code source}: {@code LIVE} for an OPEN period (figures read from the period's tasks now), {@code SNAPSHOT} for a
 * LOCKED/CLOSED one (base, breakdown and recipients from the {@code PayrollPeriodItem} rows taken at Lock, bonus from
 * {@code MonthlyBonus}; round A2: no penalty points, no rank letter). Recipients of a snapshot are the people in it — NOT the
 * current members (plan §5 H2): a removed editor still has a row ({@code member = false}).
 *
 * <p>Amounts are dong unless named {@code payout…}; a payout figure is in the editor's payout currency at
 * {@code payoutRate} (VND per unit, today's rate — Q4=B: what Record payment would pay now).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodDetailResponse {

    private PeriodInfo period;
    /** LIVE (OPEN) or SNAPSHOT (LOCKED/CLOSED). */
    private String source;
    /** True when the snapshot holds rows V82 rebuilt from the task figures at migration time (legacy LOCKED period). */
    private Boolean reconstructed;
    /** What Close must move ({@code PayrollCloseRule}): tasks not cancelled and not paid by the snapshot. */
    private Long unfinishedTaskCount;
    /**
     * Snapshotted tasks changed after Lock (see {@code …/discrepancies}), plus (round D) made-up changes that were undone since
     * ({@code CHANGE_UNDONE}); 0 for an OPEN period.
     */
    private Integer discrepancyCount;
    private Totals totals;
    private List<EditorRow> editors;
    /** Tasks of the workspace without a period (archived excluded) — the "Tasks without a period" warning. */
    private Long tasksWithoutPeriodCount;
    /** Up to 200 of them, Completed first, then newest. */
    private List<TaskWithoutPeriod> tasksWithoutPeriod;
    private Instant ratesAsOf;
    private Boolean ratesLive;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class PeriodInfo {
        private String id;
        private String workspaceId;
        private String name;
        /** OPEN, LOCKED or CLOSED. */
        private String status;
        private LocalDateTime openedAt;
        private String openedById;
        private LocalDateTime lockedAt;
        private String lockedById;
        private LocalDateTime closedAt;
        private String closedById;
        private Integer legacyMonth;
        private Integer legacyYear;
        private Integer version;
        private LocalDateTime createdAt;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Totals {
        private Integer editorCount;
        private BigDecimal base;
        private BigDecimal bonus;
        private BigDecimal total;
        /** Sum of the PAID rows' totalAmount. */
        private BigDecimal paid;
        private Integer paidCount;
        private Integer unpaidCount;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class EditorRow {
        private String userId;
        private String username;
        private String nickname;
        /** Still a member of the workspace. A snapshot recipient who was removed stays payable (H2). */
        private Boolean member;

        /** Completed tasks counted (snapshot TASK items, or live Completed tasks of the period). */
        private Long taskCount;
        /** Pay of those tasks (dong). */
        private BigDecimal completedRevenue;
        /** Sum of this editor's ADJUSTMENT rows in the period (dong, may be negative). */
        private BigDecimal adjustmentTotal;
        /** Base salary the server computes (Q1=B) = completedRevenue + adjustmentTotal. */
        private BigDecimal base;

        // Live, any status: the editor's tasks of this period still in the pending-pay set (TaskStatusCatalog.PENDING_PAY)
        // and in Quá hạn (left out of pending pay, Q4).
        private Long pendingTaskCount;
        private BigDecimal pendingRevenue;
        private Long overdueExcludedCount;
        private BigDecimal overdueExcludedRevenue;

        /** The tier this editor reached at Lock; null when outside the bonus tiers or OPEN. */
        private Bonus bonus;
        /** bonus.amount, or 0. */
        private BigDecimal bonusAmount;
        /** base + bonusAmount. */
        private BigDecimal total;

        /** The currency the editor is paid in now (PayoutCurrency, VND when none) and today's VND per unit. */
        private String payoutCurrency;
        private BigDecimal payoutRate;
        /** total converted at payoutRate (Q4=B), rounded to the currency (whole dong, else 2 places). */
        private BigDecimal payoutAmount;

        /** PAID, REVERTED (a payment was undone and none is active) or UNPAID. */
        private String paymentStatus;
        /** The active PAID row, if any. */
        private PayrollResponse payment;
        /**
         * Review fix (ka-final): the active PAID row is a LEGACY payment (recorded before payroll periods, no
         * {@code computedBase}) and its base differs from this snapshot's base: {@code base − payment.baseSalary} (positive =
         * the snapshot holds more than was paid). Null otherwise. A hint for the owner reviewing a legacy period — the payment
         * is never changed by it.
         */
        private BigDecimal legacyPaidBaseDelta;
        /** Every recorded payment of this editor in the period (PAID and REVERTED), newest first. */
        private List<PayrollResponse> payments;
        /**
         * Why the editor is not (yet) paid, empty when PAID: PERIOD_OPEN, PAYMENT_REVERTED, NOTHING_TO_PAY, NEGATIVE_BASE,
         * CHANGED_AFTER_LOCK, NOT_A_MEMBER (informational: still payable). NOTHING_TO_PAY (round A2): a person listed only for a
         * payment row (legacy) with nothing in the snapshot — penalty-only editors are no longer listed at all.
         */
        private List<String> unpaidReasons;

        /** Pay of the counted tasks by Brand › Project › Sub-folder. */
        private List<BreakdownRow> breakdown;
        private List<PayrollPeriodItemResponse> adjustments;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Bonus {
        /** Tier position 1..10 (not the rank letter). */
        private Integer rank;
        private BigDecimal percent;
        private BigDecimal revenue;
        private BigDecimal amount;
        private LocalDateTime calculatedAt;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BreakdownRow {
        private String brandName;
        /** Null when the tasks hang off the Brand directly. */
        private String projectName;
        private String projectFolderId;
        /** Null when the tasks are at the project's top level. */
        private String projectFolderName;
        private Integer clientId;
        private Long taskCount;
        private BigDecimal totalVnd;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class TaskWithoutPeriod {
        private String id;
        private String title;
        private String status;
        private Boolean completed;
        private String assigneeId;
        private String assigneeName;
        private BigDecimal value;
        private Integer clientId;
        private Integer version;
        private LocalDateTime completedAt;
        private LocalDateTime createdAt;
    }
}
