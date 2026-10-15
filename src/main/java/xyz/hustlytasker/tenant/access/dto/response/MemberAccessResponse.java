package xyz.hustlytasker.tenant.access.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;
import java.util.Map;

/**
 * One person in the Access panel ({@code GET /members/access} and every write's response). A Supervisor caller sees only
 * the keys their delegation allows and no delegation/managed-project details of anyone.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MemberAccessResponse {
    private String userId;
    private String name;
    private String username;
    private String avatarUrl;
    private WorkspaceRole role;
    /** OWNER | SUPERVISOR | EDITOR. */
    private String businessRole;
    private Map<String, MemberPermissionView> permissions;
    private List<Integer> managedProjectIds;
    private DelegationView delegation;
}
