package xyz.hustlytasker.payroll.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.payroll.entity.BonusTier;

import java.math.BigDecimal;
import java.util.List;

/**
 * {@code GET/PATCH /api/v1/profiles/{profileId}/bonus-config} (payroll period round A): the profile's bonus tiers, rank 1
 * first. No tier = no bonus at Lock (the Lock still succeeds). {@code maxTiers} = 10.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BonusConfigResponse {

    private String profileId;
    private Integer maxTiers;
    private List<Tier> tiers;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Tier {
        private Integer rank;
        private Boolean enabled;
        private BigDecimal percent;

        public static Tier fromEntity(BonusTier t) {
            return Tier.builder().rank(t.getRank()).enabled(t.getEnabled())
                    .percent(xyz.hustlytasker.payroll.util.PayrollAmounts.clean(t.getPercent())).build();
        }
    }

    public static BonusConfigResponse of(String profileId, List<BonusTier> tiers) {
        return BonusConfigResponse.builder()
                .profileId(profileId)
                .maxTiers(BonusTier.MAX_TIERS)
                .tiers(tiers.stream().map(Tier::fromEntity).toList())
                .build();
    }
}
