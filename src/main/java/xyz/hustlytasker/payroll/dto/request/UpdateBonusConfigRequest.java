package xyz.hustlytasker.payroll.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.List;

/**
 * Body of {@code PATCH /api/v1/profiles/{profileId}/bonus-config} (payroll period round A, plan §2.4, §4.5): the WHOLE list of
 * bonus tiers, replacing the previous one. Rules (checked by the service, 1596 {@code BONUS_TIER_INVALID}): {@code tiers}
 * present (empty = no bonus), at most 10, each with {@code rank} 1..10 used once, {@code enabled} set, {@code percent}
 * 0..100. Not bean-validated on purpose: every broken tier answers the same 1596 with the reason in the message.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateBonusConfigRequest {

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
    }
}
