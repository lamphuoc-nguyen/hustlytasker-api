package xyz.hustlytasker.tenant.dto.response;

import lombok.Builder;
import lombok.Data;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;

/** BG7 D1 — một workspace mà người gọi là thành viên, kèm vai trò CỦA NGƯỜI GỌI trong đó. */
@Data
@Builder
public class MyWorkspaceResponse {
    private String id;
    private String name;
    private String profileId;
    private String description;
    private xyz.hustlytasker.tenant.entity.WorkspaceStatus status;
    private WorkspaceRole myRole;
    private Boolean marketplaceOpen;
    private Integer cycleMonth;
    private Integer cycleYear;
    private LocalDateTime createdAt;

    /** The caller's view of the folder: for someone who {@code seesOnlyAssignedTasks} the marketplace does not exist. */
    public static MyWorkspaceResponse of(Workspace workspace, xyz.hustlytasker.tenant.entity.WorkspaceMember me) {
        MyWorkspaceResponse response = of(workspace, me.getRole());
        if (me.seesOnlyAssignedTasks()) {
            response.setMarketplaceOpen(false);
        }
        return response;
    }

    public static MyWorkspaceResponse of(Workspace workspace, WorkspaceRole myRole) {
        return MyWorkspaceResponse.builder()
                .id(workspace.getId())
                .name(workspace.getName())
                .profileId(workspace.getProfileId())
                .description(workspace.getDescription())
                .status(workspace.getStatus())
                .myRole(myRole)
                .marketplaceOpen(workspace.getMarketplaceOpen())
                .cycleMonth(workspace.getCycleMonth())
                .cycleYear(workspace.getCycleYear())
                .createdAt(workspace.getCreatedAt())
                .build();
    }
}
