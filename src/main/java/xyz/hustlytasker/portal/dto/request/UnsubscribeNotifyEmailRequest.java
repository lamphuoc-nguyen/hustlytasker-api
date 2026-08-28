package xyz.hustlytasker.portal.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Token trong BODY, không phải query string — cùng quyết định user 2026-08-26 của F08 D3 (giữ nó khỏi
 * access log của Caddy và khỏi Referer khi trang portal điều hướng tiếp). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnsubscribeNotifyEmailRequest {

    @NotBlank(message = "Thiếu token")
    private String token;
}
