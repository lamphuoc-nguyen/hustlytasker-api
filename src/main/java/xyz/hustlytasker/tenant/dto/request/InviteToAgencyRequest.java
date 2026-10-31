package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

/** No role: an agency invitation always gives USER. An Owner can raise it afterwards (PATCH /profiles/{id}/members/{userId}/role). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class InviteToAgencyRequest {

    @NotBlank(message = "Email hoặc username không được để trống")
    private String usernameOrEmail;

    @Size(max = 500, message = "Lời nhắn tối đa 500 ký tự")
    private String message;
}
