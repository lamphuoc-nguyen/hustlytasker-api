package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.Payroll;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PayrollResponse {

    private String id;
    private String userId;
    private Integer month;
    private Integer year;
    private BigDecimal baseSalary;
    private BigDecimal bonus;
    private BigDecimal totalAmount;
    private String status;
    private LocalDateTime paidAt;
    // V65 — what was actually paid: the currency, the amount in it, and VND per unit at the time.
    private String payoutCurrency;
    private BigDecimal payoutAmount;
    private BigDecimal payoutRate;

    public static PayrollResponse fromEntity(Payroll p) {
        return PayrollResponse.builder()
                .id(p.getId())
                .userId(p.getUserId())
                .month(p.getMonth())
                .year(p.getYear())
                .baseSalary(p.getBaseSalary())
                .bonus(p.getBonus())
                .totalAmount(p.getTotalAmount())
                .status(p.getStatus())
                .paidAt(p.getPaidAt())
                .payoutCurrency(p.getPayoutCurrency())
                .payoutAmount(p.getPayoutAmount())
                .payoutRate(p.getPayoutRate())
                .build();
    }
}
