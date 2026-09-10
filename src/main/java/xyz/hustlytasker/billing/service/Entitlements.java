package xyz.hustlytasker.billing.service;

import xyz.hustlytasker.billing.entity.PlanCode;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * Câu trả lời cho "profile này hôm nay được làm gì" — một giá trị, tính một lần mỗi request, mọi gate ở Giai
 * đoạn E hỏi qua đây, KHÔNG tự đọc bảng {@code PlanSubscription} (khuôn legacy {@code entitlements.ts}).
 *
 * <p>{@code null} ở các trần = không giới hạn. {@code readOnly} là kết luận của phép dẫn xuất; {@link #writeBlocked()}
 * mới là thứ gate dùng — nó gộp thêm công tắc tổng: chưa cưỡng chế thì không chặn ai.
 */
public record Entitlements(
        String profileId,
        boolean hasSubscription,
        String subscriptionId,
        String ownerProfileId,
        PlanCode planCode,
        EntitlementStatus status,
        boolean trialing,
        boolean readOnly,
        boolean enforced,
        LocalDateTime enforcementStart,
        Set<String> features,
        Integer seatLimit,
        Long storageLimitBytes,
        Integer invoicesPerMonth,
        Integer portalClients,
        Integer profilesIncluded,
        LocalDateTime effectiveEnd,
        Integer daysLeft,
        LocalDateTime graceEndsAt
) {
    /** Gate ghi dùng cái này: chỉ chặn khi ĐÃ cưỡng chế và đang chỉ-đọc. */
    public boolean writeBlocked() {
        return enforced && readOnly;
    }

    public boolean hasFeature(String feature) {
        return features != null && features.contains(feature);
    }

    public boolean isLocked() {
        return status == EntitlementStatus.LOCKED;
    }
}
