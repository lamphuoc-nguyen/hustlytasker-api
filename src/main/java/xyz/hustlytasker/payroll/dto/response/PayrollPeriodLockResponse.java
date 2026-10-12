package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code POST /api/v1/workspaces/{workspaceId}/payroll/periods/{periodId}/bonus} — Lock ("Calculate bonuses", plan §2.1,
 * §4.5): the period (now LOCKED), how many tasks the snapshot holds, each editor's summary as written to {@code MonthlyRank}
 * and the bonuses written to {@code MonthlyBonus}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollPeriodLockResponse {

    private PayrollPeriodResponse period;
    private Integer snapshotTaskCount;
    /** Ranked order: base desc, then task count desc, then userId. Penalty-only editors last (base 0, no task). */
    private List<EditorSummary> editors;
    private List<MonthlyBonusResponse> bonuses;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class EditorSummary {
        private String userId;
        /** Sum of the editor's TASK items, in dong. */
        private BigDecimal baseVnd;
        private Integer taskCount;
        /** Sum of ErrorLog.calculatedScore of the period's tasks charged to the editor. */
        private Integer totalPenalty;
        private String payoutCurrency;
        /** Tier rank won (1..10), null when no bonus. */
        private Integer bonusRank;
        private BigDecimal bonusPercent;
        private BigDecimal bonusAmount;
    }
}
