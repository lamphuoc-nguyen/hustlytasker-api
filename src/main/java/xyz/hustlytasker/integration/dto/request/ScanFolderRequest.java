package xyz.hustlytasker.integration.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ScanFolderRequest {
    @NotBlank(message = "Cloud link is required")
    private String cloudLink;
    
    // Additional configurations like recursive, mapping strategy, etc. can go here.
}
