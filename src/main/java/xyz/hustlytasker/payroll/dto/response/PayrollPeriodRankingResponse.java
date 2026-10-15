package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code GET /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/ranking} — the "Monthly rank" of one payroll period
 * (round E, owner decision 2026-10-14: the {@code "MonthlyRank"} table is kept and shown in the web's analytics area; round
 * E2, owner answers of 2026-10-14: ranked by money in every period, adjustments behind a workspace switch).
 *
 * <p>The rows are the period's {@code MonthlyRank} rows — the per-editor pay summary the Lock ("Calculate bonuses") writes for
 * every editor of its snapshot; legacy periods show the rows the old app wrote (linked to their period by V81/V82), plus the
 * rebuilt snapshot's editors the old app never ranked. The bonus is the period's {@code MonthlyBonus} row, the same one the
 * Salary page shows — read, never recomputed.
 *
 * <p>{@code adjustmentsCounted} is the workspace's "Count adjustments in the Monthly rank" switch ({@code WorkspaceSettings}
 * {@code monthlyRankCountsAdjustments}, off by default) as this response used it. Off: each editor is ranked by
 * {@code baseVnd}; {@code adjustmentsVnd} and {@code totals.adjustments} are null. On: by {@code baseVnd + adjustmentsVnd}
 * (the editor's ADJUSTMENT items of the period, may be negative), and editors with only adjustments are listed (0 tasks).
 *
 * <p>{@code rankingAvailable} is false while the period is OPEN: the ranking is taken at Lock, so {@code rows} is empty until
 * then, whatever the switch (leftover rows of a legacy cycle never locked are not shown — the Lock replaces them).
 *
 * <p>Amounts are dong. Positions are unique, 1..n, for every period (old-app ones included): {@code rankValueVnd} desc, then
 * {@code totalTasks} desc, then the fixed order the bonus calculation uses (userId) — so with the switch off, in a period
 * locked by this app, position n is the editor the Lock gave tier n. A row's {@code bonus.rank} can differ from its position
 * when adjustments are counted or the period comes from the old app (its bonuses were given by the old app's own ranking).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodRankingResponse {

    /** The period (same shape as the Salary page's {@code period}). */
    private PayrollPeriodDetailResponse.PeriodInfo period;
    /** False while the period is OPEN: the ranking appears at Lock ("Calculate bonuses"). */
    private Boolean rankingAvailable;
    /**
     * True when the period was locked in the old app (a rank row the old app wrote, or a snapshot V82 rebuilt): its figures
     * come from the old data and {@code period.lockedAt} is the old lock or payment time rather than a "Calculate bonuses" of
     * this app. It does not change the order (round E2). False while OPEN.
     */
    private Boolean fromOldApp;
    /**
     * Round E2 — the workspace's "Count adjustments in the Monthly rank" switch as this response used it (also while OPEN, so
     * the screen can say which way the ranking is taken).
     */
    private Boolean adjustmentsCounted;
    private Totals totals;
    /**
     * Ordered by {@code position}. Empty while OPEN, and for a locked period with nobody to rank (no snapshot editor, and —
     * with adjustments counted — no adjustment either).
     */
    private List<Row> rows;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Totals {
        private Integer editorCount;
        /** Sum of {@code baseVnd}. */
        private BigDecimal base;
        /** Sum of {@code adjustmentsVnd}; null when adjustments are not counted. */
        private BigDecimal adjustments;
        /** Sum of the bonus amounts. */
        private BigDecimal bonus;
        /** {@code base + adjustments + bonus} ({@code base + bonus} when adjustments are not counted). */
        private BigDecimal total;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Row {
        /** 1..n, unique. */
        private Integer position;
        private String userId;
        private String username;
        private String nickname;
        /** What the Salary page calls the editor: nickname, else username ("" when the user is gone). */
        private String displayName;
        private String avatarUrl;
        /** Completed tasks of the editor in the Lock's snapshot ({@code MonthlyRank.totalTasks}); 0 for adjustments only. */
        private Integer totalTasks;
        /** The editor's snapshot pay ({@code MonthlyRank.baseVnd}: their completed tasks, the figure bonus tiers use). */
        private BigDecimal baseVnd;
        /**
         * Round E2 — the editor's adjustments of the period (sum of its ADJUSTMENT items, may be negative or 0) when
         * {@code adjustmentsCounted}; null otherwise.
         */
        private BigDecimal adjustmentsVnd;
        /** Round E2 — what the position is decided on: {@code baseVnd + adjustmentsVnd} (just {@code baseVnd} when off). */
        private BigDecimal rankValueVnd;
        /** The editor's payout currency at Lock (VND when the row has none). */
        private String payoutCurrency;
        /** The period's bonus of this editor ({@code MonthlyBonus}, as given at Lock), null when none. */
        private Bonus bonus;
        /** {@code bonus.amount}, 0 when no bonus. */
        private BigDecimal bonusAmount;
        /** {@code rankValueVnd + bonusAmount}. */
        private BigDecimal total;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Bonus {
        /** The bonus tier (1..10) the editor won at Lock — may differ from the row's position (see the class doc). */
        private Integer rank;
        private BigDecimal percent;
        private BigDecimal amount;
    }
}
