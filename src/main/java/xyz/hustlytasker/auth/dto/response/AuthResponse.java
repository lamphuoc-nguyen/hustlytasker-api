package xyz.hustlytasker.auth.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;
import xyz.hustlytasker.user.dto.response.UserResponse;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AuthResponse {

    private String accessToken;
    private String refreshToken;

    @Builder.Default
    private String tokenType = "Bearer";

    private Long expiresIn;
    private UserResponse user;
}
