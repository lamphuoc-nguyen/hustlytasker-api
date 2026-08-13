package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class InviteToWorkspaceResponse {
    private boolean directAdd;
    private boolean reinvite;
    // Chỉ có giá trị khi directAdd=true.
    private String memberId;
    // Chỉ có giá trị khi directAdd=false.
    private String invitationId;
}
