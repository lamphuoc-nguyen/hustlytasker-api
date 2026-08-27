package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/review/share/unsubscribe} — F08 D3.
 *
 * <p>Token đi trong BODY, không phải query string: đây là lời gọi thật sự huỷ đăng ký (lựa chọn của
 * user 2026-08-26 — {@code GET} chỉ xem trước, {@code POST} mới thay đổi trạng thái), và giữ token ra
 * khỏi URL cũng giữ nó ra khỏi access log của Caddy lẫn Referer của trình duyệt.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnsubscribeGuestRequest {

    @NotBlank(message = "Thiếu token")
    private String token;
}
