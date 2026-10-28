package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewFolder;
import xyz.hustlytasker.review.repository.ReviewFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Editor scope for the file explorer (Storage). A workspace MEMBER — an editor — opens the folders of the projects and
 * tasks they work on: a folder tagged with one of their tasks or one of their projects (and everything under it), and
 * an asset of one of their tasks or inside such a folder. The folders above those are shown only as the way down to
 * them. Admins see the whole tree ({@link Optional#empty()}). Inside their open folders an editor may upload and add
 * subfolders; every other explorer write (rename, move, copy, group, stack, detach, share, trash) is admin-only.
 */
@Component
@RequiredArgsConstructor
public class EditorFileScope {

    /** Same cap as the explorer's own tree read. */
    private static final int TREE_CAP = 5000;

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskRepository taskRepository;
    private final ClientRepository clientRepository;
    private final ReviewFolderRepository folderRepository;
    private final xyz.hustlytasker.task.repository.ProjectFolderRepository projectFolderRepository;
    private final TrashedProjectFolders trashedProjectFolders;

    /**
     * What one editor may see in one workspace, worked out once per request: {@code open} folders (theirs, with
     * everything below) and {@code navigable} folders (open ones plus the folders above them).
     */
    public record Scope(Set<String> taskIds, Set<String> clientIds, Set<String> open, Set<String> navigable) {

        /** A project (client id) one of the editor's tasks belongs to. */
        public boolean hasProject(Integer clientId) {
            return clientId != null && clientIds.contains(String.valueOf(clientId));
        }

        public boolean canOpen(ReviewFolder folder) {
            return open.contains(folder.getId());
        }

        public boolean canNavigate(ReviewFolder folder) {
            return navigable.contains(folder.getId());
        }

        public boolean canSee(ReviewAsset asset) {
            return (asset.getTaskId() != null && taskIds.contains(asset.getTaskId()))
                    || (asset.getFolderId() != null && open.contains(asset.getFolderId()));
        }
    }

    public boolean isAdmin(String callerUserId, String workspaceId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> TaskAccessGuard.isAdmin(member.getRole()))
                .orElse(false);
    }

    /** The caller's scope, or empty for an admin (no scope applies). Membership itself is checked by the caller. */
    public Optional<Scope> of(String callerUserId, String workspaceId) {
        if (isAdmin(callerUserId, workspaceId)) {
            return Optional.empty();
        }
        Set<String> taskIds = new HashSet<>(taskRepository.findAssignedTaskIds(workspaceId, callerUserId));
        // A task of a project in the Trash is out of the explorer until the project is restored.
        taskIds.removeAll(trashedProjectFolders.trashedTaskIds(taskIds));
        Set<String> projectFolderIds = new HashSet<>(taskRepository.findAssignedProjectFolderIds(workspaceId, callerUserId));
        projectFolderIds.removeIf(id -> projectFolderRepository.findByIdAndWorkspaceId(id, workspaceId)
                .filter(f -> "INDEPENDENT".equals(f.getResourceMode())).isEmpty());
        Set<String> clientIds = new HashSet<>();
        List<Integer> assigned = taskRepository.findAssignedClientIds(workspaceId, callerUserId);
        for (Client client : clientRepository.findAllById(assigned)) {
            clientIds.add(String.valueOf(client.getId()));
        }

        List<ReviewFolder> folders = folderRepository.findByWorkspaceIdAndDeletedAtIsNullOrderByNameAsc(
                workspaceId, Limit.of(TREE_CAP + 1));
        if (folders.size() > TREE_CAP) {
            throw new AppException(ErrorCode.REVIEW_TREE_TOO_LARGE);
        }
        folders = trashedProjectFolders.visible(folders);
        Map<String, ReviewFolder> byId = new HashMap<>();
        folders.forEach(f -> byId.put(f.getId(), f));

        Set<String> open = new HashSet<>();
        Set<String> navigable = new HashSet<>();
        for (ReviewFolder folder : folders) {
            if (grantedThroughAncestors(folder, byId, taskIds, clientIds, projectFolderIds)) {
                open.add(folder.getId());
                // The way down: every folder above an open one can be entered, to list just this path.
                String parent = folder.getParentId();
                int guard = 0;
                while (parent != null && guard++ < 256 && navigable.add(parent)) {
                    ReviewFolder p = byId.get(parent);
                    parent = p == null ? null : p.getParentId();
                }
            }
        }
        navigable.addAll(open);
        return Optional.of(new Scope(taskIds, clientIds, open, navigable));
    }

    /** Throws the explorer's one "not found" when an editor may not open {@code folder} (admins always may). */
    public void requireNavigable(Optional<Scope> scope, ReviewFolder folder) {
        if (scope.isPresent() && !scope.get().canNavigate(folder)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
    }

    public void requireOpen(Optional<Scope> scope, ReviewFolder folder) {
        if (scope.isPresent() && !scope.get().canOpen(folder)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
    }

    public void requireVisible(Optional<Scope> scope, ReviewAsset asset) {
        if (scope.isPresent() && !scope.get().canSee(asset)) {
            throw new AppException(ErrorCode.REVIEW_FOLDER_NOT_FOUND);
        }
    }

    /**
     * One file, without building the whole scope when it is plainly theirs: admins, then the editor's own task's
     * file, then the folder rule.
     */
    public boolean canSee(String callerUserId, String workspaceId, ReviewAsset asset) {
        if (isAdmin(callerUserId, workspaceId)) {
            return true;
        }
        if (asset.getTaskId() != null
                && taskRepository.findAssignedTaskIds(workspaceId, callerUserId).contains(asset.getTaskId())) {
            return true;
        }
        return of(callerUserId, workspaceId).map(scope -> scope.canSee(asset)).orElse(true);
    }

    /** Explorer writes other than adding files and folders (rename, move, copy, group, stack, detach): admins only. */
    public void requireWriter(String callerUserId, String workspaceId) {
        if (!isAdmin(callerUserId, workspaceId)) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }

    private static boolean grantedThroughAncestors(ReviewFolder folder, Map<String, ReviewFolder> byId,
                                                   Set<String> taskIds, Set<String> clientIds, Set<String> projectFolderIds) {
        ReviewFolder current = folder;
        int guard = 0;
        boolean granted = false;
        while (current != null && guard++ < 256) {
            if (current.getProjectFolderId() != null) {
                // D1/D6 grants and a readable project root do not open a sibling folder's raw files.
                return projectFolderIds.contains(current.getProjectFolderId());
            }
            if ((current.getTaskId() != null && taskIds.contains(current.getTaskId()))
                    || (current.getClientId() != null && clientIds.contains(current.getClientId()))) {
                granted = true;
            }
            current = current.getParentId() == null ? null : byId.get(current.getParentId());
        }
        return granted;
    }
}
