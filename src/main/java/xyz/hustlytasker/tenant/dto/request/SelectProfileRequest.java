package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SelectProfileRequest {

    @NotBlank(message = "profileId không được để trống")
    private String profileId;
}
