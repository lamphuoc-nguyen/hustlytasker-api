package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;

/**
 * Q-A2-4: ADMIN hệ thống cấp ngoại lệ tay. Trần THAY THẾ trần gói (không cộng thêm); {@code until} rỗng = vĩnh
 * viễn; {@code note} bắt buộc (DB CHECK {@code plan_subscription_override_needs_note} là hàng rào thứ hai).
 * Gỡ override = endpoint riêng, không phải gửi request rỗng.
 */
public record OverrideRequest(
        @Min(1) Integer seats,
        @Min(1) Long storageBytes,
        LocalDateTime until,
        @NotBlank @Size(max = 500) String note
) {
}
