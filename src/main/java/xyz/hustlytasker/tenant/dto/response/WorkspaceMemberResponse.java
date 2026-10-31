package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;

@Data
@Builder
public class WorkspaceMemberResponse {
    private String id;
    private String userId;
    private String workspaceId;
    private WorkspaceRole role;
    private LocalDateTime joinedAt;
    private boolean assignedOnly;

    public static WorkspaceMemberResponse fromEntity(WorkspaceMember member) {
        return WorkspaceMemberResponse.builder()
                .id(member.getId())
                .userId(member.getUserId())
                .workspaceId(member.getWorkspaceId())
                .role(member.getRole())
                .joinedAt(member.getJoinedAt())
                .assignedOnly(member.seesOnlyAssignedTasks())
                .build();
    }
}
