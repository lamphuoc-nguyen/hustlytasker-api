package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Body của {@code POST /api/v1/review/share/{slug}/subscribe/verify-pin} — F08 D2. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VerifyGuestPinRequest {

    @NotBlank(message = "Thiếu email")
    @Email(message = "Email không hợp lệ")
    private String email;

    @NotBlank(message = "Thiếu mã xác minh")
    private String code;
}
