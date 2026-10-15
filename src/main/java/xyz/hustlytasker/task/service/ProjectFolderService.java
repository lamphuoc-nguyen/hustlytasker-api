package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.ProjectFolderRequest;
import xyz.hustlytasker.task.dto.response.ProjectFolderResponse;

import java.util.List;

/**
 * Velox project folders (V32): subfolders grouping a project's tasks. Reads are workspace MEMBER (anyone who sees the
 * project's tasks); writes are workspace ADMIN plus the plan write lock, like task writes.
 */
public interface ProjectFolderService {

    /** Same membership, task and effective-view/edit scope as the folder tree; never grants Storage access. */
    xyz.hustlytasker.task.entity.ProjectFolder requireReadable(String callerUserId, String workspaceId, String folderId);

    /** Base team content access: an assigned editor or a workspace administrator. View grants only open navigation. */
    boolean canReadTeamContent(String callerUserId, String workspaceId, String folderId);

    /** Serializes setup/copy with folder removal. Caller must still check each selected content edit permission. */
    xyz.hustlytasker.task.entity.ProjectFolder lockForContent(String callerUserId, String workspaceId, String folderId);

    /** Owner, or Supervisor with all three D1 edits. Deactivation is Owner-only. */
    void requireSetup(String callerUserId, String workspaceId, String folderId, boolean ownerOnly);

    void changeResourceMode(String callerUserId, String workspaceId, String folderId, boolean independent);

    /** {@code clientId} null = every folder in the workspace (the sidebar tree); otherwise one project's. */
    List<ProjectFolderResponse> list(String callerUserId, String workspaceId, Integer clientId);

    ProjectFolderResponse create(String callerUserId, String workspaceId, ProjectFolderRequest request);

    ProjectFolderResponse rename(String callerUserId, String workspaceId, String folderId, ProjectFolderRequest request);

    /** Its tasks move back to the project's top level; none are deleted. */
    void delete(String callerUserId, String workspaceId, String folderId);
}
