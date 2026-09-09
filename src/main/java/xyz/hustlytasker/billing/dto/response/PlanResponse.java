package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.math.BigDecimal;
import java.util.List;

/** Bảng giá công khai (§3.1) — {@code null} = không giới hạn, đúng như entity. */
public record PlanResponse(
        PlanCode code,
        String label,
        BigDecimal monthlyVnd,
        BigDecimal annualMonthlyVnd,
        BigDecimal monthlyUsd,
        BigDecimal annualMonthlyUsd,
        Integer seatsIncluded,
        Integer seatCap,
        BigDecimal extraSeatVnd,
        Long storageBytes,
        Integer trialDays,
        String videoQuality,
        Integer fairUseMinutesPerMonth,
        Integer invoicesPerMonth,
        Integer portalClients,
        Integer profilesIncluded,
        Integer retentionDays,
        List<String> features
) {
    public static PlanResponse from(Plan p) {
        return new PlanResponse(p.getCode(), p.getLabel(), p.getMonthlyVnd(), p.getAnnualMonthlyVnd(),
                p.getMonthlyUsd(), p.getAnnualMonthlyUsd(), p.getSeatsIncluded(), p.getSeatCap(),
                p.getExtraSeatVnd(), p.getStorageBytes(), p.getTrialDays(), p.getVideoQuality(),
                p.getFairUseMinutesPerMonth(), p.getInvoicesPerMonth(), p.getPortalClients(),
                p.getProfilesIncluded(), p.getRetentionDays(), p.getFeatures());
    }
}
