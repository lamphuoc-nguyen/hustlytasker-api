package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Body của {@code POST /api/v1/review/share/{slug}/unlock} — F08 B3, sequence msg#10. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnlockShareRequest {

    @NotBlank(message = "Mật khẩu không được để trống")
    private String password;
}
