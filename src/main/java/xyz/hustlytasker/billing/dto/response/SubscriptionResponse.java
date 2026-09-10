package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;

import java.time.LocalDateTime;

/**
 * Trạng thái THÔ của thuê bao (cột trong DB) — cho màn quản trị gói của OWNER. Quyền dùng thực tế
 * ({@code ACTIVE}/{@code GRACE}/{@code LOCKED}, trần đã áp override, {@code daysLeft}, {@code enforced}) là
 * {@code EntitlementsResponse} ở Giai đoạn D/E — hai thứ cố ý tách: một cái nói "DB ghi gì", cái kia nói
 * "hôm nay bạn được làm gì".
 */
public record SubscriptionResponse(
        String id,
        String ownerProfileId,
        PlanCode planCode,
        SubscriptionStatus status,
        BillingInterval billingInterval,
        Integer purchasedSeats,
        LocalDateTime trialEndsAt,
        LocalDateTime currentPeriodStart,
        LocalDateTime currentPeriodEnd,
        LocalDateTime graceEndsAt,
        LocalDateTime canceledAt,
        boolean hasOverride,
        Integer overrideSeats,
        Long overrideStorageBytes,
        LocalDateTime overrideUntil,
        LocalDateTime createdAt,
        /**
         * H24 — hai trường để UI nói thẳng với khách: <i>"Bạn đang dùng gói {@code retainedPlanCode} tới
         * {@code effectivePlanFrom}, sau đó tự chuyển sang gói {@code planCode}"</i>.
         *
         * <p>{@code null} = không có chuyển tiếp nào đang chạy. Khác {@code null} thì <b>bắt buộc hiện ra</b>:
         * không nói gì mới là thứ sinh ticket — khách vừa bấm xuống gói, hoá đơn kỳ sau rẻ đi, nhưng tính năng
         * gói cao vẫn còn; im lặng thì họ sẽ tưởng lượt xuống gói không ăn.
         */
        PlanCode retainedPlanCode,
        LocalDateTime effectivePlanFrom
) {
    public static SubscriptionResponse from(PlanSubscription s) {
        boolean hasOverride = s.getOverrideSeats() != null || s.getOverrideStorageBytes() != null;
        return new SubscriptionResponse(s.getId(), s.getOwnerProfileId(), s.getPlanCode(), s.getStatus(),
                s.getBillingInterval(), s.getPurchasedSeats(), s.getTrialEndsAt(), s.getCurrentPeriodStart(),
                s.getCurrentPeriodEnd(), s.getGraceEndsAt(), s.getCanceledAt(), hasOverride,
                s.getOverrideSeats(), s.getOverrideStorageBytes(), s.getOverrideUntil(), s.getCreatedAt(),
                s.getRetainedPlanCode(), s.getEffectivePlanFrom());
    }
}
