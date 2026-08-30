package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.BonusConfig;

import java.math.BigDecimal;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BonusConfigResponse {

    private String id;
    private String profileId;
    private Boolean top1Enabled;
    private BigDecimal top1Percent;
    private Boolean top2Enabled;
    private BigDecimal top2Percent;
    private Boolean top3Enabled;
    private BigDecimal top3Percent;

    public static BonusConfigResponse fromEntity(BonusConfig c) {
        return BonusConfigResponse.builder()
                .id(c.getId())
                .profileId(c.getProfileId())
                .top1Enabled(c.getTop1Enabled())
                .top1Percent(c.getTop1Percent())
                .top2Enabled(c.getTop2Enabled())
                .top2Percent(c.getTop2Percent())
                .top3Enabled(c.getTop3Enabled())
                .top3Percent(c.getTop3Percent())
                .build();
    }
}
