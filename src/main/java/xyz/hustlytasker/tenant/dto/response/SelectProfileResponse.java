package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class SelectProfileResponse {
    // Trả kèm token trong body cho client Bearer (mobile/API); web client dùng cookie đã được re-set.
    private String accessToken;
    private String activeProfileId;
}
