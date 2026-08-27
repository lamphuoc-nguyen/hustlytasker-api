package xyz.hustlytasker.review.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** F08 A2 — raw bearer token, chỉ trả về đúng một lần trong response body này. */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GuestIdentityResponse {
    private String guestToken;
    private String name;
    private String email;
}
