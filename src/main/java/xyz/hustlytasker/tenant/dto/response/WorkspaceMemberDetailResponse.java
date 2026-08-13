package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;

@Data
@Builder
public class WorkspaceMemberDetailResponse {
    private String id;
    private String userId;
    private String workspaceId;
    private WorkspaceRole role;
    private LocalDateTime joinedAt;
    private String username;
    private String displayName;
    private String avatarUrl;

    // username/displayName/avatarUrl come from the user module (fetched separately by the caller
    // via its exposed service/repository) — WorkspaceMember itself only stores userId.
    public static WorkspaceMemberDetailResponse fromEntity(
            WorkspaceMember member, String username, String displayName, String avatarUrl) {
        return WorkspaceMemberDetailResponse.builder()
                .id(member.getId())
                .userId(member.getUserId())
                .workspaceId(member.getWorkspaceId())
                .role(member.getRole())
                .joinedAt(member.getJoinedAt())
                .username(username)
                .displayName(displayName)
                .avatarUrl(avatarUrl)
                .build();
    }
}
