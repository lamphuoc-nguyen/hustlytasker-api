package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.review.entity.GuestDecision;

/**
 * Body của {@code POST /api/v1/review/share/{slug}/decision} — F08 C3, sequence msg#30/#35
 * ({@code parseBody(guestDecisionSchema)}).
 *
 * <p>{@code note} là tuỳ chọn và được lưu THÀNH MỘT COMMENT (msg#48), kể cả khi quyết định là một
 * no-op vì đã đúng đích rồi (msg#46) — xem {@code GuestDecisionServiceImpl.persistDecisionNote}.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubmitGuestDecisionRequest implements GuestIdentityFields {

    @NotBlank(message = "Thiếu versionId")
    private String versionId;

    @NotNull(message = "Thiếu quyết định")
    private GuestDecision decision;

    private String note;

    private String guestName;

    @Email(message = "Email không hợp lệ")
    private String guestEmail;
}
