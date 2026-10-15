package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.ProjectFolderRequest;
import xyz.hustlytasker.task.dto.response.ProjectFolderResponse;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.ProjectFolderService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ProjectFolderServiceImpl implements ProjectFolderService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** Waves and content groups of one campaign — a handful in practice; the cap stops a runaway script. */
    static final int MAX_FOLDERS_PER_PROJECT = 100;

    private final WorkspaceAccessService workspaceAccessService;
    private final TaskAccessGuard taskAccessGuard;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final ProjectFolderRepository folderRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final xyz.hustlytasker.tenant.access.EffectiveAccessService effectiveAccessService;

    @Override
    @Transactional(readOnly = true)
    public ProjectFolder requireReadable(String callerUserId, String workspaceId, String folderId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        taskAccessGuard.loadActiveWorkspace(workspaceId);
        ProjectFolder folder = load(workspaceId, folderId);
        if (!isAdmin(callerUserId, workspaceId)
                && !taskRepository.findAssignedProjectFolderIds(workspaceId, callerUserId).contains(folderId)) {
            var access = effectiveAccessService.effective(callerUserId, workspaceId);
            boolean granted = java.util.Arrays.stream(xyz.hustlytasker.tenant.access.AccessPermission.values())
                    .filter(key -> key != xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY)
                    .anyMatch(key -> access.covers(key, folder.getClientId())
                            && access.scope(key).mode() != xyz.hustlytasker.tenant.access.AccessMode.OWN);
            if (!granted) throw new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND);
        }
        return folder;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean canReadTeamContent(String callerUserId, String workspaceId, String folderId) {
        requireReadable(callerUserId, workspaceId, folderId);
        return isAdmin(callerUserId, workspaceId)
                || taskRepository.findAssignedProjectFolderIds(workspaceId, callerUserId).contains(folderId);
    }

    @Override
    @Transactional
    public ProjectFolder lockForContent(String callerUserId, String workspaceId, String folderId) {
        requireReadable(callerUserId, workspaceId, folderId);
        return folderRepository.findLockedByIdAndWorkspaceId(folderId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND));
    }

    @Override
    @Transactional
    public void requireSetup(String callerUserId, String workspaceId, String folderId, boolean ownerOnly) {
        authorizeWrite(callerUserId, workspaceId);
        ProjectFolder folder = lockForContent(callerUserId, workspaceId, folderId);
        var access = effectiveAccessService.effective(callerUserId, workspaceId);
        if (access.isOwner()) return;
        if (ownerOnly || !java.util.List.of(
                xyz.hustlytasker.tenant.access.AccessPermission.EDIT_BRIEF,
                xyz.hustlytasker.tenant.access.AccessPermission.EDIT_LINKS,
                xyz.hustlytasker.tenant.access.AccessPermission.EDIT_CONTACTS)
                .stream().allMatch(key -> access.covers(key, folder.getClientId()))) {
            throw new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED);
        }
    }

    @Override
    @Transactional
    public void changeResourceMode(String callerUserId, String workspaceId, String folderId, boolean independent) {
        requireSetup(callerUserId, workspaceId, folderId, !independent);
        ProjectFolder folder = load(workspaceId, folderId);
        if (independent && "INDEPENDENT".equals(folder.getResourceMode())) {
            throw new AppException(ErrorCode.PROJECT_FOLDER_ALREADY_ACTIVATED);
        }
        folder.setResourceMode(independent ? "INDEPENDENT" : "PENDING");
        if (independent) {
            folder.setActivatedAt(LocalDateTime.now());
            folder.setActivatedById(callerUserId);
        }
        folderRepository.saveAndFlush(folder);
        audit(independent ? "PROJECT_FOLDER_ACTIVATED" : "PROJECT_FOLDER_DEACTIVATED", callerUserId, workspaceId, folderId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectFolderResponse> list(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        List<ProjectFolder> folders = clientId == null
                ? folderRepository.findByWorkspaceIdOrderBySortOrderAscNameAsc(workspaceId)
                : folderRepository.findByWorkspaceIdAndClientIdOrderBySortOrderAscNameAsc(workspaceId, clientId);
        // Editor scope: a MEMBER sees the folders that hold one of their tasks, counted by their tasks alone.
        String editorId = isAdmin(callerUserId, workspaceId) ? null : callerUserId;
        if (editorId != null) {
            java.util.Set<String> mine = new java.util.HashSet<>(
                    taskRepository.findAssignedProjectFolderIds(workspaceId, editorId));
            var access = effectiveAccessService.effective(callerUserId, workspaceId);
            folders = folders.stream().filter(folder -> mine.contains(folder.getId())
                    || java.util.Arrays.stream(xyz.hustlytasker.tenant.access.AccessPermission.values())
                    .filter(permission -> permission != xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY)
                    .anyMatch(permission -> access.covers(permission, folder.getClientId())
                            && access.scope(permission).mode() != xyz.hustlytasker.tenant.access.AccessMode.OWN)).toList();
        }
        if (folders.isEmpty()) {
            return List.of();
        }
        return withStats(workspaceId, folders, editorId);
    }

    private boolean isAdmin(String callerUserId, String workspaceId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> TaskAccessGuard.isAdmin(member.getRole()))
                .orElse(false);
    }

    /**
     * Each folder with its live-task count and latest task change — one grouped query for the lot. With
     * {@code editorId}, only that editor's tasks are counted.
     */
    private List<ProjectFolderResponse> withStats(String workspaceId, List<ProjectFolder> folders, String editorId) {
        Map<String, Object[]> stats = new HashMap<>();
        List<String> folderIds = folders.stream().map(ProjectFolder::getId).toList();
        List<Object[]> rows = editorId == null
                ? taskRepository.projectFolderStats(workspaceId, folderIds, TaskStatusCatalog.CANCELLED_ANY)
                : taskRepository.projectFolderStatsForAssignee(workspaceId, editorId, folderIds,
                        TaskStatusCatalog.CANCELLED_ANY);
        for (Object[] row : rows) {
            stats.put((String) row[0], row);
        }
        return folders.stream().map(folder -> {
            Object[] row = stats.get(folder.getId());
            return row == null
                    ? ProjectFolderResponse.of(folder, 0, null)
                    : ProjectFolderResponse.of(folder, (Long) row[1], (LocalDateTime) row[2]);
        }).toList();
    }

    @Override
    @Transactional
    public ProjectFolderResponse create(String callerUserId, String workspaceId, ProjectFolderRequest request) {
        Workspace workspace = authorizeWrite(callerUserId, workspaceId);
        Integer clientId = request.getClientId();
        // The project must be a client of this workspace's profile — same answer for "no such client" and "someone else's".
        if (clientId == null || clientRepository.findByIdAndProfileId(clientId, workspace.getProfileId()).isEmpty()) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE);
        }
        String name = request.getName().trim();
        if (folderRepository.countByWorkspaceIdAndClientId(workspaceId, clientId) >= MAX_FOLDERS_PER_PROJECT) {
            throw new AppException(ErrorCode.PROJECT_FOLDER_LIMIT);
        }
        if (folderRepository.existsByWorkspaceIdAndClientIdAndNameIgnoreCase(workspaceId, clientId, name)) {
            throw new AppException(ErrorCode.PROJECT_FOLDER_NAME_TAKEN);
        }
        ProjectFolder saved = saveUniquelyNamed(ProjectFolder.builder()
                .workspaceId(workspaceId)
                .clientId(clientId)
                .name(name)
                .sortOrder((int) folderRepository.countByWorkspaceIdAndClientId(workspaceId, clientId))
                .createdById(callerUserId)
                .activatedAt(LocalDateTime.now())
                .activatedById(callerUserId)
                .build());
        audit("PROJECT_FOLDER_CREATED", callerUserId, workspaceId, saved.getId());
        return ProjectFolderResponse.of(saved, 0, null);
    }

    @Override
    @Transactional
    public ProjectFolderResponse rename(String callerUserId, String workspaceId, String folderId,
                                        ProjectFolderRequest request) {
        authorizeWrite(callerUserId, workspaceId);
        ProjectFolder folder = load(workspaceId, folderId);
        String name = request.getName().trim();
        if (folderRepository.existsByWorkspaceIdAndClientIdAndNameIgnoreCaseAndIdNot(
                workspaceId, folder.getClientId(), name, folderId)) {
            throw new AppException(ErrorCode.PROJECT_FOLDER_NAME_TAKEN);
        }
        folder.setName(name);
        ProjectFolder saved = saveUniquelyNamed(folder);
        audit("PROJECT_FOLDER_RENAMED", callerUserId, workspaceId, folderId);
        return withStats(workspaceId, List.of(saved), null).get(0);
    }

    /**
     * The exists-check above answers the common case; two admins naming a folder alike at the same moment both pass
     * it, and the case-insensitive unique index stops the second — reported as the same 1364, not a 500.
     */
    private ProjectFolder saveUniquelyNamed(ProjectFolder folder) {
        try {
            return folderRepository.saveAndFlush(folder);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.PROJECT_FOLDER_NAME_TAKEN);
        }
    }

    @Override
    @Transactional
    public void delete(String callerUserId, String workspaceId, String folderId) {
        authorizeWrite(callerUserId, workspaceId);
        ProjectFolder folder = folderRepository.findLockedByIdAndWorkspaceId(folderId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND));
        folder.setDeletedAt(LocalDateTime.now());
        folder.setDeletedById(callerUserId);
        folderRepository.saveAndFlush(folder);
        // Keep owned content and storage identity for restoration; tasks remain at the project level.
        taskRepository.unfileProjectFolder(workspaceId, folderId);
        audit("PROJECT_FOLDER_DELETED", callerUserId, workspaceId, folderId);
    }

    private Workspace authorizeWrite(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = taskAccessGuard.loadActiveWorkspace(workspaceId);
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return workspace;
    }

    private ProjectFolder load(String workspaceId, String folderId) {
        return folderRepository.findByIdAndWorkspaceId(folderId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.PROJECT_FOLDER_NOT_FOUND));
    }

    private static void audit(String event, String callerUserId, String workspaceId, String folderId) {
        AUDIT_LOG.info("event={} userId={} workspaceId={} folderId={}", event, callerUserId, workspaceId, folderId);
    }
}
