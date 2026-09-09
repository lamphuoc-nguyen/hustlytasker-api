package xyz.hustlytasker.billing.dto.response;

import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanRedemptionCode;

import java.time.LocalDateTime;

/** Màn ADMIN — trả CẢ chuỗi code (admin là người phát nó); người dùng thường không bao giờ thấy DTO này. */
public record RedemptionCodeResponse(
        String id,
        String code,
        PlanCode planCode,
        Integer durationDays,
        Integer maxUses,
        Integer usedCount,
        LocalDateTime redeemExpiresAt,
        String note,
        LocalDateTime revokedAt,
        LocalDateTime createdAt
) {
    public static RedemptionCodeResponse from(PlanRedemptionCode c) {
        return new RedemptionCodeResponse(c.getId(), c.getCode(), c.getPlanCode(), c.getDurationDays(),
                c.getMaxUses(), c.getUsedCount(), c.getRedeemExpiresAt(), c.getNote(), c.getRevokedAt(),
                c.getCreatedAt());
    }
}
