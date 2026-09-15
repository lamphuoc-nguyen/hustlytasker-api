package xyz.hustlytasker.task.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/** AF G3 — kết quả {@code quote}. {@code priceUSD} là {@code null} với non-admin (D-AF-31); {@code wageVND} ai cũng thấy. */
@Getter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PricingQuoteResponse {

    private String ruleId;
    private String ruleName;
    private String ruleType;
    private Integer durationSeconds;
    private BigDecimal priceUSD;
    private BigDecimal wageVND;
}
