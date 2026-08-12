package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;

import java.time.LocalDateTime;

@Data
@Builder
public class WorkspaceResponse {
    private String id;
    private String name;
    private String description;
    private String profileId;
    private Boolean marketplaceOpen;
    private WorkspaceStatus status;
    private LocalDateTime createdAt;

    public static WorkspaceResponse fromEntity(Workspace workspace) {
        return WorkspaceResponse.builder()
                .id(workspace.getId())
                .name(workspace.getName())
                .description(workspace.getDescription())
                .profileId(workspace.getProfileId())
                .marketplaceOpen(workspace.getMarketplaceOpen())
                .status(workspace.getStatus())
                .createdAt(workspace.getCreatedAt())
                .build();
    }
}
