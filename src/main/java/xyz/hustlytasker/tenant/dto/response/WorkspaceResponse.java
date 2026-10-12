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
    /**
     * Legacy (HustlyTasker): the month this workspace stood for when a workspace was one month's books. Kept as data only —
     * payroll period round A (KE-HOACH-KY-LUONG §2.7): pay is split by PayrollPeriod inside the workspace, Roll over is gone,
     * and nothing reads these to decide a period any more (V80 named the legacy periods after them).
     */
    private Integer cycleMonth;
    private Integer cycleYear;

    public static WorkspaceResponse fromEntity(Workspace workspace) {
        return WorkspaceResponse.builder()
                .id(workspace.getId())
                .name(workspace.getName())
                .description(workspace.getDescription())
                .profileId(workspace.getProfileId())
                .marketplaceOpen(workspace.getMarketplaceOpen())
                .status(workspace.getStatus())
                .createdAt(workspace.getCreatedAt())
                .cycleMonth(workspace.getCycleMonth())
                .cycleYear(workspace.getCycleYear())
                .build();
    }
}
