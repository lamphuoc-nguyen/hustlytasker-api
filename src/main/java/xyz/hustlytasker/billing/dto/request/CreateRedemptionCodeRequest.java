package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import xyz.hustlytasker.billing.entity.PlanCode;

import java.time.LocalDateTime;

/** ADMIN hệ thống phát code (Q-A2-2). {@code note} BẮT BUỘC — phát cho ai / chiến dịch nào, 6 tháng sau còn biết. */
public record CreateRedemptionCodeRequest(
        @NotNull PlanCode planCode,
        @NotNull @Min(1) @Max(730) Integer durationDays,
        @Min(1) @Max(10_000) Integer maxUses,
        LocalDateTime redeemExpiresAt,
        @NotBlank @Size(max = 500) String note
) {
    public int maxUsesOrOne() {
        return maxUses == null ? 1 : maxUses;
    }
}
