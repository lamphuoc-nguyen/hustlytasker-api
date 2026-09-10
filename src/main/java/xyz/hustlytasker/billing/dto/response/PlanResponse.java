package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.math.BigDecimal;
import java.util.List;

/**
 * Bảng giá công khai (§3.1) — {@code null} = không giới hạn, đúng như entity.
 *
 * <p><b>CHỈ USD, từ 2026-09-10.</b> Ba trường {@code monthlyVnd} / {@code annualMonthlyVnd} /
 * {@code extraSeatVnd} đã bị gỡ khỏi record này khi chủ dự án chốt tính giá bằng USD: cột vẫn còn trong
 * bảng {@code Plan} nhưng không ai trả chúng ra nữa. Lý do gỡ chứ không giữ làm "giá tham khảo": không có
 * cơ chế nào cập nhật tỉ giá, nên một cặp số VND đứng yên sẽ lệch dần khỏi số thực thu và thành thứ khách
 * đọc rồi tin. Một nguồn sự thật: USD.
 */
public record PlanResponse(
        PlanCode code,
        String label,
        BigDecimal monthlyUsd,
        BigDecimal annualMonthlyUsd,
        Integer seatsIncluded,
        Integer seatCap,
        BigDecimal extraSeatUsd,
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
        return new PlanResponse(p.getCode(), p.getLabel(),
                p.getMonthlyUsd(), p.getAnnualMonthlyUsd(), p.getSeatsIncluded(), p.getSeatCap(),
                p.getExtraSeatUsd(), p.getStorageBytes(), p.getTrialDays(), p.getVideoQuality(),
                p.getFairUseMinutesPerMonth(), p.getInvoicesPerMonth(), p.getPortalClients(),
                p.getProfilesIncluded(), p.getRetentionDays(), p.getFeatures());
    }
}
