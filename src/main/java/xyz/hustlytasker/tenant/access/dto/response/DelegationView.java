package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** A Supervisor's active delegation. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DelegationView {
    private String id;
    private List<String> allowedPermissions;
    private String maxMode;
    private List<Integer> clientIds;
    private boolean allEditors;
    private List<String> editorUserIds;
    private String grantedById;
    private LocalDateTime updatedAt;
}
