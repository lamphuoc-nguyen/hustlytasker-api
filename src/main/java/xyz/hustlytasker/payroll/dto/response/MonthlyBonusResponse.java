package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.MonthlyBonus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MonthlyBonusResponse {

    private String id;
    private String userId;
    private Integer month;
    private Integer year;
    // Vị trí top-N (1/2/3) — KHÔNG PHẢI chữ cái rank, xem javadoc MonthlyBonus.
    private Integer rank;
    private BigDecimal revenue;
    private BigDecimal bonusPercent;
    private BigDecimal bonusAmount;
    private LocalDateTime calculatedAt;

    public static MonthlyBonusResponse fromEntity(MonthlyBonus b) {
        return MonthlyBonusResponse.builder()
                .id(b.getId())
                .userId(b.getUserId())
                .month(b.getMonth())
                .year(b.getYear())
                .rank(b.getRank())
                .revenue(b.getRevenue())
                .bonusPercent(b.getBonusPercent())
                .bonusAmount(b.getBonusAmount())
                .calculatedAt(b.getCalculatedAt())
                .build();
    }
}
