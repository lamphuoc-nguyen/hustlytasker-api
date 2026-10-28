package xyz.hustlytasker.task.scope;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * One caller's scope for one view at one location (SPEC.md §3.2): the caller's effective scope ∩ the location. Every
 * consumer applies it IN SQL through the parameter pairs below — the one predicate
 *
 * <pre>
 * t.workspaceId = :ws
 * AND (:anyClient = true OR t.clientId IN :clientIds)
 * AND (:anyOwner = true OR t.assigneeId = :ownUserId)
 * AND (:anyFolder = true OR t.projectFolderId = :projectFolderId)
 * </pre>
 *
 * <p>The collections passed to a query are never empty and the strings never null: a never-matching sentinel goes with the
 * matching {@code any*} flag, so JPQL {@code IN} stays valid.
 *
 * @param workspaceId     the workspace
 * @param all             no project bound (WORKSPACE, or OWN without a project bound, and no location)
 * @param clientIds       the project bound, expanded through sub-projects (null when {@code all}); never empty otherwise
 * @param ownUserId       OWN: only tasks assigned to this person (the caller); null otherwise
 * @param projectFolderId the subfolder being viewed, or null
 * @param money           the caller's money visibility, for whatever this view shows that is money
 */
public record ResolvedViewScope(String workspaceId, boolean all, Set<Integer> clientIds, String ownUserId,
                                String projectFolderId, MoneyVisibility money) {

    private static final List<Integer> NO_CLIENT = List.of(-1);
    private static final String NO_ID = "";

    public ResolvedViewScope {
        clientIds = all || clientIds == null ? null : Set.copyOf(clientIds);
    }

    /** OWN: the caller sees only their own tasks (and per-person figures of themselves only). */
    public boolean ownOnly() {
        return ownUserId != null;
    }

    /** The scope reaches every task of the workspace (no bound at all). */
    public boolean wholeWorkspace() {
        return all && ownUserId == null && projectFolderId == null;
    }

    public boolean anyClient() {
        return all;
    }

    public Collection<Integer> clientIdsParam() {
        return all || clientIds == null || clientIds.isEmpty() ? NO_CLIENT : clientIds;
    }

    public boolean anyOwner() {
        return ownUserId == null;
    }

    public String ownUserIdParam() {
        return ownUserId == null ? NO_ID : ownUserId;
    }

    public boolean anyFolder() {
        return projectFolderId == null;
    }

    public String projectFolderIdParam() {
        return projectFolderId == null ? NO_ID : projectFolderId;
    }

    /** Whether a task with these keys falls inside the scope (single records already loaded; lists filter in SQL). */
    public boolean admits(Integer clientId, String assigneeId, String taskProjectFolderId) {
        if (!all && (clientId == null || clientIds == null || !clientIds.contains(clientId))) {
            return false;
        }
        if (ownUserId != null && !ownUserId.equals(assigneeId)) {
            return false;
        }
        return projectFolderId == null || projectFolderId.equals(taskProjectFolderId);
    }
}
