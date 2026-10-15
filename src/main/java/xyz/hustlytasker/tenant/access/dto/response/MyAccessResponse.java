package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;
import java.util.Map;

/** {@code GET /workspaces/{ws}/me/access} — what the caller may see and edit here, resolved now. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MyAccessResponse {
    private WorkspaceRole role;
    /** OWNER | SUPERVISOR | EDITOR. */
    private String businessRole;
    /** Every key, in catalogue order. */
    private Map<String, AccessPermissionView> permissions;
    /** Stored managed projects (raw ids; Supervisors only). */
    private List<Integer> managedProjectIds;
    /** The caller's active delegation, if they are a Supervisor holding one. */
    private DelegationView delegation;
}
