package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class AcceptInvitationResponse {
    private String workspaceId;
    private String workspaceName;
}
