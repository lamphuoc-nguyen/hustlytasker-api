package xyz.hustlytasker.billing.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/** Q-A2-2: nhập gift/trial code. Bảng chữ A–Z + 2–9 (bỏ 0/O/1/I/L), 8–16 ký tự; service chuẩn hoá chữ hoa. */
public record RedeemCodeRequest(
        @NotBlank @Pattern(regexp = "^[A-Za-z2-9]{8,16}$") String code
) {
}
