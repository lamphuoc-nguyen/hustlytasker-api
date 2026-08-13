package xyz.hustlytasker.tenant.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RequestCrossTeamAccessRequest {

    @NotBlank(message = "targetProfileId không được để trống")
    private String targetProfileId;
}
