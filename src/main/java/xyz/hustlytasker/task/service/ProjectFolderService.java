package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.ProjectFolderRequest;
import xyz.hustlytasker.task.dto.response.ProjectFolderResponse;

import java.util.List;

/**
 * Velox project folders (V32): subfolders grouping a project's tasks. Reads are workspace MEMBER (anyone who sees the
 * project's tasks); writes are workspace ADMIN plus the plan write lock, like task writes.
 */
public interface ProjectFolderService {

    /** {@code clientId} null = every folder in the workspace (the sidebar tree); otherwise one project's. */
    List<ProjectFolderResponse> list(String callerUserId, String workspaceId, Integer clientId);

    ProjectFolderResponse create(String callerUserId, String workspaceId, ProjectFolderRequest request);

    ProjectFolderResponse rename(String callerUserId, String workspaceId, String folderId, ProjectFolderRequest request);

    /** Its tasks move back to the project's top level; none are deleted. */
    void delete(String callerUserId, String workspaceId, String folderId);
}
