package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.Payroll;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static xyz.hustlytasker.payroll.util.PayrollAmounts.clean;

/**
 * One recorded payment of an editor in a payroll period ({@code Payroll} row): the PAID one, or a REVERTED one kept with
 * who/when/why (Q5=A). Answer of Record payment / Revert payment, a row of the Salary page's payment history and of
 * {@code GET /users/me/payroll}.
 *
 * <p>Amounts are dong except {@code payoutAmount} (in {@code payoutCurrency}); {@code payoutRate} is VND per unit of it on the
 * payment date (Q4=B). {@code computedBase} is the server's base (sum of the editor's TASK + ADJUSTMENT items, Q1=B; null on
 * legacy rows); {@code baseSalary} differs from it only with {@code baseOverrideReason}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollResponse {

    private String id;
    private String userId;
    private String workspaceId;
    private String payrollPeriodId;
    /** Name of the period (filled by the reads that know it; null otherwise). */
    private String periodName;
    // Legacy cycle of rows recorded before payroll periods (null on rows of app-made periods).
    private Integer month;
    private Integer year;
    private BigDecimal computedBase;
    private BigDecimal baseSalary;
    private String baseOverrideReason;
    private BigDecimal bonus;
    private BigDecimal totalAmount;
    /** PAID or REVERTED (legacy UNPAID rows are never returned). */
    private String status;
    private LocalDateTime paidAt;
    // V65 / Q4=B — what was actually paid: the currency, the amount in it, and VND per unit at the time.
    private String payoutCurrency;
    private BigDecimal payoutAmount;
    private BigDecimal payoutRate;
    private LocalDateTime revertedAt;
    private String revertedById;
    private String revertReason;
    private LocalDateTime createdAt;

    public static PayrollResponse fromEntity(Payroll p) {
        return fromEntity(p, null);
    }

    public static PayrollResponse fromEntity(Payroll p, String periodName) {
        return PayrollResponse.builder()
                .id(p.getId())
                .userId(p.getUserId())
                .workspaceId(p.getWorkspaceId())
                .payrollPeriodId(p.getPayrollPeriodId())
                .periodName(periodName)
                .month(p.getMonth())
                .year(p.getYear())
                .computedBase(clean(p.getComputedBase()))
                .baseSalary(clean(p.getBaseSalary()))
                .baseOverrideReason(p.getBaseOverrideReason())
                .bonus(clean(p.getBonus()))
                .totalAmount(clean(p.getTotalAmount()))
                .status(p.getStatus())
                .paidAt(p.getPaidAt())
                .payoutCurrency(p.getPayoutCurrency())
                .payoutAmount(clean(p.getPayoutAmount()))
                .payoutRate(clean(p.getPayoutRate()))
                .revertedAt(p.getRevertedAt())
                .revertedById(p.getRevertedById())
                .revertReason(p.getRevertReason())
                .createdAt(p.getCreatedAt())
                .build();
    }
}
