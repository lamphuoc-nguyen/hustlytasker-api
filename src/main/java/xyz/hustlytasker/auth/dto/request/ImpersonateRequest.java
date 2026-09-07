package xyz.hustlytasker.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ImpersonateRequest {
    @NotBlank(message = "Target User ID is required")
    private String targetUserId;
}
