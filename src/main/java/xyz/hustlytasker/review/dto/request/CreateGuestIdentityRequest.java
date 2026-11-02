package xyz.hustlytasker.review.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Body của {@code POST /api/v1/review/share/{slug}/identity} — F08 B4, sequence msg#23-24. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateGuestIdentityRequest {

    @NotBlank(message = "Tên không được để trống")
    private String name;

    /** Optional. A plain link asks for a name only: anyone the team wants to reach is a contact it invites. */
    @Email(message = "Email không hợp lệ")
    private String email;
}
