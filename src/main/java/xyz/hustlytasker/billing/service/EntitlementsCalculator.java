package xyz.hustlytasker.billing.service;

import lombok.extern.slf4j.Slf4j;
import xyz.hustlytasker.billing.entity.Plan;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Phép dẫn xuất THUẦN (không DB, không Spring, {@code now} tiêm được) — chép hình dạng từ legacy {@code derive.ts},
 * thứ đã chạy thật ở hustlytasker.xyz, đổi hai chỗ cho khớp F17: có {@code TRIALING} tự phát (D3.1/D3.2) và
 * có {@code PAST_DUE} (Paddle auto-charge, D9).
 *
 * <p>Vì sao dẫn xuất chứ không đọc cột {@code status} thô: sweep có thể chậm một ngày, override vĩnh viễn không
 * có {@code currentPeriodEnd} nào, và khách không được khoá sớm chỉ vì cron chưa chạy. Cột thô là "cổng nói gì";
 * giá trị này là "hôm nay bạn được làm gì".
 *
 * <p>Thứ tự ưu tiên khi nhiều mốc cùng tồn tại: đang thử HOẶC trong kỳ đã trả HOẶC có override còn hạn ⇒
 * {@code ACTIVE}; hết tất cả ⇒ {@code GRACE} tới {@code graceEndsAt} (cột nếu cron đã ghi, không thì
 * mốc-hết-hiệu-lực-cuối + {@code graceDays}); qua đó ⇒ {@code LOCKED}. Override là trần THAY THẾ (không cộng thêm).
 */
@Slf4j
public final class EntitlementsCalculator {

    private EntitlementsCalculator() {
    }

    /**
     * @param enforcementStartRaw chuỗi ISO-8601 local từ {@code app.billing.enforcement-start}; rỗng = chưa cưỡng
     *                            chế; gõ sai ⇒ <b>fail-open + log ERROR</b> (một lỗi chính tả không được khoá nhầm
     *                            cả hệ thống — legacy chọn đúng như vậy).
     */
    /**
     * ⚠️ {@code plan} là <b>GÓI HIỆU LỰC</b> do {@code EntitlementsServiceImpl} phân giải, KHÔNG nhất thiết
     * bằng {@code sub.getPlanCode()}: sau một lượt xuống gói, quyền còn giữ ở gói cũ tới hết kỳ đã trả (H24).
     * Vì thế {@code Entitlements.planCode} lấy từ {@code plan}, không lấy từ {@code sub} — nếu không thì bản
     * thân Entitlements tự mâu thuẫn: báo gói STUDIO mà trần ghế lại của AGENCY.
     */
    public static Entitlements derive(String profileId, PlanSubscription sub, Plan plan,
                                      LocalDateTime now, String enforcementStartRaw, int graceDays) {
        LocalDateTime enforcementStart = parseEnforcementStart(enforcementStartRaw);
        boolean enforced = enforcementStart != null && !now.isBefore(enforcementStart);

        if (sub == null || plan == null) {
            return locked(profileId, false, null, null, enforced, enforcementStart);
        }

        boolean overrideDeclared = sub.getOverrideSeats() != null || sub.getOverrideStorageBytes() != null;
        boolean hasOverrideGrant = overrideDeclared
                && (sub.getOverrideUntil() == null || !now.isAfter(sub.getOverrideUntil()));
        boolean permanentOverride = hasOverrideGrant && sub.getOverrideUntil() == null;

        boolean inTrial = sub.getStatus() == SubscriptionStatus.TRIALING
                && sub.getTrialEndsAt() != null && !now.isAfter(sub.getTrialEndsAt());
        // PAST_DUE: Paddle đang retry (D9 Smart Retries) — khách giữ quyền tới hết kỳ đã trả, chỉ nhận thông báo.
        // CANCELED: huỷ hiệu lực cuối kỳ (D9) — dùng nốt kỳ đã trả.
        boolean paidStatus = sub.getStatus() == SubscriptionStatus.ACTIVE
                || sub.getStatus() == SubscriptionStatus.PAST_DUE
                || sub.getStatus() == SubscriptionStatus.CANCELED;
        boolean inPaidPeriod = paidStatus && sub.getCurrentPeriodEnd() != null && !now.isAfter(sub.getCurrentPeriodEnd());

        // Giai đoạn F: trần override chỉ THAY THẾ khi override còn hạn — cột còn đó sau overrideUntil không có
        // nghĩa là còn hiệu lực (test anExpiredOverrideNoLongerGrantsAnything… đỏ trước khi có dòng này).
        Integer seatLimit = hasOverrideGrant && sub.getOverrideSeats() != null ? sub.getOverrideSeats()
                : Math.min(plan.getSeatCap(), plan.getSeatsIncluded() + nz(sub.getPurchasedSeats()));
        Long storageLimit = hasOverrideGrant && sub.getOverrideStorageBytes() != null ? sub.getOverrideStorageBytes()
                : (inTrial ? plan.getTrialStorageBytes() : plan.getStorageBytes());
        Set<String> features = Set.copyOf(plan.getFeatures());

        if (inTrial || inPaidPeriod || hasOverrideGrant) {
            LocalDateTime effectiveEnd = permanentOverride ? null : latest(
                    inTrial ? sub.getTrialEndsAt() : null,
                    inPaidPeriod ? sub.getCurrentPeriodEnd() : null,
                    hasOverrideGrant ? sub.getOverrideUntil() : null);
            return new Entitlements(profileId, true, sub.getId(), sub.getOwnerProfileId(), plan.getCode(),
                    EntitlementStatus.ACTIVE, inTrial, false, enforced, enforcementStart, features,
                    seatLimit, storageLimit, plan.getInvoicesPerMonth(), plan.getPortalClients(),
                    plan.getProfilesIncluded(), effectiveEnd, daysLeft(now, effectiveEnd), null,
                    plan.getVideoQuality(), plan.getRetentionDays());
        }

        LocalDateTime lastEnd = latest(sub.getTrialEndsAt(), sub.getCurrentPeriodEnd(), sub.getOverrideUntil());
        if (lastEnd == null) {
            // Có bản ghi nhưng chưa từng kích hoạt (PENDING chờ webhook) — chưa có gì để "hết hạn".
            return locked(profileId, true, sub.getId(), sub.getOwnerProfileId(), enforced, enforcementStart);
        }
        LocalDateTime graceEnd = sub.getGraceEndsAt() != null ? sub.getGraceEndsAt() : lastEnd.plusDays(graceDays);
        if (!now.isAfter(graceEnd)) {
            return new Entitlements(profileId, true, sub.getId(), sub.getOwnerProfileId(), plan.getCode(),
                    EntitlementStatus.GRACE, false, true, enforced, enforcementStart, features,
                    seatLimit, storageLimit, plan.getInvoicesPerMonth(), plan.getPortalClients(),
                    plan.getProfilesIncluded(), lastEnd, 0, graceEnd, plan.getVideoQuality(), plan.getRetentionDays());
        }
        return locked(profileId, true, sub.getId(), sub.getOwnerProfileId(), enforced, enforcementStart);
    }

    private static Entitlements locked(String profileId, boolean hasSub, String subId, String ownerProfileId,
                                       boolean enforced, LocalDateTime enforcementStart) {
        return new Entitlements(profileId, hasSub, subId, ownerProfileId, null, EntitlementStatus.LOCKED, false, true,
                enforced, enforcementStart, Set.of(), 0, 0L, 0, 0, 0, null, null, null, null, null);
    }

    static LocalDateTime parseEnforcementStart(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(raw.trim());
        } catch (DateTimeParseException e) {
            log.error("F17: app.billing.enforcement-start không đọc được (\"{}\") — coi như CHƯA cưỡng chế.", raw);
            return null;
        }
    }

    private static LocalDateTime latest(LocalDateTime... candidates) {
        return Stream.of(candidates).filter(d -> d != null).max(LocalDateTime::compareTo).orElse(null);
    }

    private static Integer daysLeft(LocalDateTime now, LocalDateTime end) {
        if (end == null) {
            return null;
        }
        long seconds = Duration.between(now, end).getSeconds();
        return (int) Math.max(0, (seconds + 86_399) / 86_400);
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
