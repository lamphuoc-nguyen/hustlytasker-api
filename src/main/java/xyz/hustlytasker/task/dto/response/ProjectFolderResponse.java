package xyz.hustlytasker.task.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.task.entity.ProjectFolder;

import java.time.LocalDateTime;

/** A project folder tile: "3 deliverables · Updated today". */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectFolderResponse {

    private String id;
    private Integer clientId;
    private String name;
    private int sortOrder;
    private String resourceMode;
    private LocalDateTime activatedAt;
    /** Live tasks filed here — cancelled and archived ones don't count. */
    private long taskCount;
    /** The later of the folder's own change and its newest task change. */
    private LocalDateTime updatedAt;
    private LocalDateTime createdAt;

    public static ProjectFolderResponse of(ProjectFolder folder, long taskCount, LocalDateTime lastTaskChange) {
        LocalDateTime updated = folder.getUpdatedAt();
        if (lastTaskChange != null && (updated == null || lastTaskChange.isAfter(updated))) {
            updated = lastTaskChange;
        }
        return ProjectFolderResponse.builder()
                .id(folder.getId())
                .clientId(folder.getClientId())
                .name(folder.getName())
                .sortOrder(folder.getSortOrder())
                .resourceMode(folder.getResourceMode())
                .activatedAt(folder.getActivatedAt())
                .taskCount(taskCount)
                .updatedAt(updated)
                .createdAt(folder.getCreatedAt())
                .build();
    }
}
