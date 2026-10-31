package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.InvitationScope;

@Data
@Builder
public class AcceptInvitationResponse {
    private InvitationScope scope;
    // Null for an agency invitation: joining the agency adds no folder.
    private String workspaceId;
    private String workspaceName;
    private String profileId;
    private String profileName;
}
