package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * {@code GET /api/v1/workspaces/{workspaceId}/payroll/me/pending?periodId=} — the CALLER's own pay in one payroll period
 * ("My pay", KE-HOACH-KY-LUONG §2.6): <i>In progress</i> and <i>Approved, not yet paid</i>. The paid history is
 * {@code GET /users/me/payroll}. Default period: the workspace's newest OPEN one; {@code payrollPeriodId} is null (and every
 * figure 0) when the workspace has no OPEN period and none was asked for.
 *
 * <p>Spec v2 §4 / Q4: a task in Quá hạn is NOT pending pay until a manager puts it back into the flow — {@code overdueExcluded*}
 * are those tasks, shown apart. Payout figures are in the caller's payout currency at today's rate (Q4=B, an estimate: a
 * payment converts at the rate of its own day).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MyPendingPayResponse {

    private String workspaceId;
    private String userId;
    private String payrollPeriodId;
    private String periodName;
    /** OPEN, LOCKED or CLOSED; null when no period. */
    private String periodStatus;

    private String payoutCurrency;
    private BigDecimal payoutRate;

    // In progress: the caller's tasks of the period in TaskStatusCatalog.PENDING_PAY (Quá hạn not included).
    private Long pendingTaskCount;
    private BigDecimal pendingRevenue;
    private BigDecimal pendingPayout;

    // The caller's tasks of the period in Quá hạn — left out of the pending figures above (Q4).
    private Long overdueExcludedCount;
    private BigDecimal overdueExcludedRevenue;
    private BigDecimal overdueExcludedPayout;

    // Approved, not yet paid: Completed pay of the period not paid yet — live Completed tasks of an OPEN period, the caller's
    // snapshot rows (tasks + adjustments) of a LOCKED/CLOSED one while no payment is recorded; 0 once paid.
    private Long approvedTaskCount;
    /** Dong: the tasks' pay plus, in a LOCKED/CLOSED period, the caller's adjustments. */
    private BigDecimal approvedRevenue;
    /** The caller's bonus of a LOCKED/CLOSED period not paid yet (0 otherwise — bonuses are computed at Lock). */
    private BigDecimal approvedBonus;
    /** (approvedRevenue + approvedBonus) in the payout currency. */
    private BigDecimal approvedPayout;
    private List<BrandPay> approvedByBrand;
    /** The caller has a PAID payment in this period. */
    private Boolean paid;

    private Instant ratesAsOf;
    private Boolean ratesLive;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class BrandPay {
        /** Null for pay outside any brand (a task without a client, or an adjustment not tied to a task). */
        private String brandName;
        private Long taskCount;
        private BigDecimal revenue;
    }
}
