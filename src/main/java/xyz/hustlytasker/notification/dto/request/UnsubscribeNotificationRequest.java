package xyz.hustlytasker.notification.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * F12 msg#71 — thân request của POST huỷ nhận email.
 *
 * <p><b>Token nằm trong BODY chứ không phải query string</b>, đúng lựa chọn user đã chốt cho F08 D3
 * (2026-08-26) và cùng lý do: query string đi vào access log của Caddy và vào header {@code Referer}
 * khi trang xác nhận điều hướng tiếp. GET xem trước vẫn nhận token qua query — nó chỉ là một link
 * người ta bấm từ email, không có cách nào khác để mang token.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnsubscribeNotificationRequest {

    @NotBlank(message = "Thiếu token huỷ nhận email")
    private String token;
}
