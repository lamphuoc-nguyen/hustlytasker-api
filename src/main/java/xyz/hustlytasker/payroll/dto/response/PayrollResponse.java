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
                .build();
    }
}
