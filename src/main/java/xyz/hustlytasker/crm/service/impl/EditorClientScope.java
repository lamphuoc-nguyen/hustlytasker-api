package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Editor scope for the CRM reads (the Projects tree, brand folders, a project's brief, links and pages). A workspace
 * MEMBER — an editor — sees the projects they have a task in and the brands those projects sit under, nothing else;
 * the scope is derived from their assigned tasks, as on HustlyTasker, so an admin never maintains a list. Admins see
 * everything ({@link Optional#empty()}).
 */
@Component
@RequiredArgsConstructor
public class EditorClientScope {

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskRepository taskRepository;
    private final ClientRepository clientRepository;
    private final xyz.hustlytasker.tenant.access.EffectiveAccessService effectiveAccessService;

    /** Navigation includes explicitly granted projects; opening their content still uses each resource's own guard. */
    public Optional<Set<Integer>> navigationClientIds(String callerUserId, String workspaceId, WorkspaceRole role,
                                                      String profileId) {
        Optional<Set<Integer>> assigned = visibleClientIds(callerUserId, workspaceId, role, profileId);
        if (assigned.isEmpty()) return assigned;
        Set<Integer> visible = new HashSet<>(assigned.get());
        var access = effectiveAccessService.effective(callerUserId, workspaceId);
        Set<Integer> granted = new HashSet<>();
        for (var permission : xyz.hustlytasker.tenant.access.AccessPermission.values()) {
            if (permission == xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY) continue;
            var scope = access.scope(permission);
            if (scope.mode() == xyz.hustlytasker.tenant.access.AccessMode.WORKSPACE) return Optional.empty();
            if (scope.mode() == xyz.hustlytasker.tenant.access.AccessMode.PROJECTS) granted.addAll(scope.clientIds());
        }
        for (Client client : clientRepository.findAllById(granted)) {
            if (!profileId.equals(client.getProfileId())) continue;
            visible.add(client.getId());
            if (client.getParentId() != null) visible.add(client.getParentId());
        }
        return Optional.of(visible);
    }

    /**
     * The caller's role in the workspace, MEMBER+ required — the same generic WORKSPACE_ACCESS_DENIED as
     * {@code WorkspaceAccessService.verifyAccess}, so an outsider learns nothing.
     */
    public WorkspaceRole requireMember(String callerUserId, String workspaceId) {
        // The shared guard first: membership plus the plan's lock, before anything else is read.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        WorkspaceRole role = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(WorkspaceMember::getRole)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (!role.isAtLeast(WorkspaceRole.MEMBER)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
        return role;
    }

    public static boolean isAdmin(WorkspaceRole role) {
        return role == WorkspaceRole.OWNER || role == WorkspaceRole.ADMIN;
    }

    /**
     * The clients an editor may see in this workspace: every client one of their live tasks belongs to, plus the
     * parent brand of each. Empty when the caller is an admin (no scope applies).
     */
    public Optional<Set<Integer>> visibleClientIds(String callerUserId, String workspaceId, WorkspaceRole role,
                                                   String profileId) {
        if (isAdmin(role)) {
            return Optional.empty();
        }
        List<Integer> assigned = taskRepository.findAssignedClientIds(workspaceId, callerUserId);
        Set<Integer> visible = new HashSet<>();
        for (Client client : clientRepository.findAllById(assigned)) {
            if (!profileId.equals(client.getProfileId())) {
                continue;
            }
            visible.add(client.getId());
            if (client.getParentId() != null) {
                visible.add(client.getParentId());
            }
        }
        return Optional.of(visible);
    }

    /**
     * Read access to one client for a MEMBER+ caller: admins always, an editor only inside their scope — otherwise the
     * same CRM_CLIENT_NOT_FOUND_IN_PROFILE a missing client gets, so another project's id can't be probed.
     */
    public void requireVisible(String callerUserId, String workspaceId, WorkspaceRole role, String profileId,
                               Integer clientId) {
        Optional<Set<Integer>> scope = visibleClientIds(callerUserId, workspaceId, role, profileId);
        if (scope.isPresent() && !scope.get().contains(clientId)) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE);
        }
    }
}
