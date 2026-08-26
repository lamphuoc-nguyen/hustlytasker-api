package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Body của {@code POST /api/v1/review/share/{slug}/subscribe/request-pin} — F08 D2.
 *
 * <p>Chỉ có email: PIN xác minh quyền sở hữu hộp thư, không gắn với một asset cụ thể. Xem
 * {@code GuestSubscriptionRepository.markVerified} cho lý do phạm vi là {@code (email, shareLinkId)}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RequestGuestPinRequest {

    @NotBlank(message = "Thiếu email")
    @Email(message = "Email không hợp lệ")
    private String email;
}
