package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.SaveTaskDocumentRequest;
import xyz.hustlytasker.task.dto.response.TaskDocumentResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskDocumentService;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * VX-D26 Document tasks. Access goes through {@link TaskAccessGuard} like every {@code /tasks/{id}} endpoint (a task in
 * another workspace looks exactly like a missing one). The text is stored as sent; readers sanitize it.
 */
@Service
@RequiredArgsConstructor
public class TaskDocumentServiceImpl implements TaskDocumentService {

    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final UserRepository userRepository;
    private final EntitlementsService entitlementsService;
    private final Clock clock;
    // Start gate (V102): the task's content stays closed to its assigned editor until Start, while the workspace requires it.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public TaskDocumentResponse get(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = load(callerUserId, taskId);
        workspace(ctx.task()).ifPresent(w -> entitlementsService.assertStaffAccessAllowed(w.getProfileId()));
        return toResponse(ctx.task(), canEdit(ctx, callerUserId));
    }

    @Override
    @Transactional
    public TaskDocumentResponse save(String callerUserId, String taskId, SaveTaskDocumentRequest request) {
        TaskAccessGuard.TaskContext ctx = load(callerUserId, taskId);
        if (!canEdit(ctx, callerUserId)) {
            throw new AppException(ErrorCode.TASK_DOCUMENT_EDIT_DENIED);
        }
        Workspace workspace = workspace(ctx.task()).orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        String html = request.html().isBlank() ? null : request.html();
        if (taskRepository.casSaveDocument(taskId, request.baseVersion(), html, callerUserId, LocalDateTime.now(clock)) == 0) {
            throw new AppException(ErrorCode.TASK_DOCUMENT_CONFLICT);
        }
        Task fresh = taskRepository.findById(taskId).orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        return toResponse(fresh, true);
    }

    /** A member of the task's workspace, and the task must be a document (anything else has no text to edit). */
    private TaskAccessGuard.TaskContext load(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = TaskAccessGuard.resolveContext(
                taskRepository, workspaceMemberRepository, callerUserId, taskId, WorkspaceRole.MEMBER);
        if (ctx.task().getKind() != TaskKind.DOCUMENT) {
            throw new AppException(ErrorCode.TASK_NOT_DOCUMENT);
        }
        startGate.requireOpen(ctx, callerUserId);
        return ctx;
    }

    /** The same people who move a task along: workspace admins and whoever holds it now. */
    private static boolean canEdit(TaskAccessGuard.TaskContext ctx, String callerUserId) {
        return ctx.isAdmin() || callerUserId.equals(ctx.task().getAssigneeId());
    }

    private Optional<Workspace> workspace(Task task) {
        return task.getWorkspaceId() == null ? Optional.empty() : workspaceRepository.findById(task.getWorkspaceId());
    }

    private TaskDocumentResponse toResponse(Task task, boolean canEdit) {
        TaskDocumentResponse.Person by = task.getDocumentUpdatedById() == null ? null
                : userRepository.findById(task.getDocumentUpdatedById()).map(TaskDocumentServiceImpl::person).orElse(null);
        return new TaskDocumentResponse(task.getId(), task.getDocument(), task.getDocumentVersion(),
                task.getDocumentUpdatedAt(), by, canEdit);
    }

    private static TaskDocumentResponse.Person person(User u) {
        String name = u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
        return new TaskDocumentResponse.Person(u.getId(), name, u.getAvatarUrl());
    }
}
