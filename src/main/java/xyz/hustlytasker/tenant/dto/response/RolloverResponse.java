package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class RolloverResponse {
    private String sourceWorkspaceId;
    private String newWorkspaceId;
    private String newWorkspaceName;
    private int tasksCopied;
}
