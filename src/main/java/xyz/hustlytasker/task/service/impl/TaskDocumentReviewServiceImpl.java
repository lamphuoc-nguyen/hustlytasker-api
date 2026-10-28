package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.DocumentCommentRequest;
import xyz.hustlytasker.task.dto.response.DocumentCommentResponse;
import xyz.hustlytasker.task.dto.response.DocumentRevisionResponse;
import xyz.hustlytasker.task.dto.response.TaskDocumentResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskDocumentComment;
import xyz.hustlytasker.task.entity.TaskDocumentRevision;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskDocumentCommentRepository;
import xyz.hustlytasker.task.repository.TaskDocumentRevisionRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.service.TaskDocumentReviewService;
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
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * VX-E04. Access goes through {@link TaskAccessGuard} like the document itself (a task in another workspace looks like
 * a missing one). Note bodies are plain text; the document's HTML is stored as sent and sanitized by readers.
 */
@Service
@RequiredArgsConstructor
public class TaskDocumentReviewServiceImpl implements TaskDocumentReviewService {

    /** A runaway script's ceiling, far above any real review. */
    static final int MAX_COMMENTS_PER_TASK = 2_000;

    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final UserRepository userRepository;
    private final EntitlementsService entitlementsService;
    private final TaskDocumentRevisionRepository revisionRepository;
    private final TaskDocumentCommentRepository commentRepository;
    private final Clock clock;
    // Start gate (V102): the task's content stays closed to its assigned editor until Start, while the workspace requires it.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public List<DocumentRevisionResponse> versions(String callerUserId, String taskId) {
        Task task = read(callerUserId, taskId).task();
        List<TaskDocumentRevision> rows = revisionRepository.findByWorkspaceIdAndTaskIdOrderByNumberDesc(task.getWorkspaceId(), taskId);
        Map<String, TaskDocumentResponse.Person> people = people(rows.stream().map(TaskDocumentRevision::getCreatedById).toList());
        return rows.stream().map(r -> toResponse(r, false, people)).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DocumentRevisionResponse version(String callerUserId, String taskId, int number) {
        Task task = read(callerUserId, taskId).task();
        TaskDocumentRevision row = revisionRepository.findByWorkspaceIdAndTaskIdAndNumber(task.getWorkspaceId(), taskId, number)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND));
        return toResponse(row, true, people(List.of(Objects.toString(row.getCreatedById(), ""))));
    }

    @Override
    @Transactional
    public DocumentRevisionResponse createVersion(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = write(callerUserId, taskId);
        if (!canEdit(ctx, callerUserId)) {
            throw new AppException(ErrorCode.TASK_DOCUMENT_EDIT_DENIED);
        }
        Task task = ctx.task();
        String html = task.getDocument();
        if (html == null || html.replaceAll("<[^>]*>", "").replace("&nbsp;", " ").isBlank()) {
            throw new AppException(ErrorCode.TASK_DOCUMENT_EMPTY);
        }
        // Serialises two "New version" clicks on the same task: the second waits, then sees the first's row.
        revisionRepository.lockForTask(taskId);
        TaskDocumentRevision latest = revisionRepository
                .findFirstByWorkspaceIdAndTaskIdOrderByNumberDesc(task.getWorkspaceId(), taskId).orElse(null);
        if (latest != null && html.equals(latest.getHtml())) {
            return toResponse(latest, true, people(List.of(Objects.toString(latest.getCreatedById(), ""))));
        }
        TaskDocumentRevision saved = revisionRepository.save(TaskDocumentRevision.builder()
                .workspaceId(task.getWorkspaceId())
                .taskId(taskId)
                .number(latest == null ? 1 : latest.getNumber() + 1)
                .html(html)
                .createdById(callerUserId)
                .createdAt(LocalDateTime.now(clock))
                .build());
        return toResponse(saved, true, people(List.of(callerUserId)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<DocumentCommentResponse> comments(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = read(callerUserId, taskId);
        List<TaskDocumentComment> rows = commentRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtAsc(ctx.task().getWorkspaceId(), taskId);
        Map<String, TaskDocumentResponse.Person> people = people(rows.stream()
                .flatMap(c -> Stream.of(c.getAuthorId(), c.getResolvedById())).toList());
        boolean canEdit = canEdit(ctx, callerUserId);
        return rows.stream().map(c -> toResponse(c, callerUserId, canEdit, people)).toList();
    }

    @Override
    @Transactional
    public DocumentCommentResponse addComment(String callerUserId, String taskId, DocumentCommentRequest request) {
        TaskAccessGuard.TaskContext ctx = write(callerUserId, taskId);
        Task task = ctx.task();
        if (commentRepository.countByWorkspaceIdAndTaskId(task.getWorkspaceId(), taskId) >= MAX_COMMENTS_PER_TASK) {
            throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
        }
        String kind = request.kind() == null ? TaskDocumentComment.COMMENT : request.kind();
        String body = request.body() == null ? "" : request.body().strip();
        TaskDocumentComment.TaskDocumentCommentBuilder row = TaskDocumentComment.builder()
                .workspaceId(task.getWorkspaceId())
                .taskId(taskId)
                .authorId(callerUserId)
                .body(body)
                .status(TaskDocumentComment.OPEN);

        if (request.parentId() != null) {
            // A reply: plain text under a top-level note of the same task — no anchor of its own, one level deep.
            TaskDocumentComment parent = commentRepository.findByIdAndWorkspaceIdAndTaskId(request.parentId(), task.getWorkspaceId(), taskId)
                    .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_COMMENT_NOT_FOUND));
            if (parent.getParentId() != null || !TaskDocumentComment.COMMENT.equals(kind) || body.isEmpty()
                    || request.quote() != null || request.suggestion() != null) {
                throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
            }
            row.parentId(parent.getId()).kind(TaskDocumentComment.COMMENT).revision(parent.getRevision());
        } else {
            boolean suggestion = TaskDocumentComment.SUGGESTION.equals(kind);
            if (!suggestion && !TaskDocumentComment.COMMENT.equals(kind)) {
                throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
            }
            String quote = request.quote();
            boolean hasQuote = quote != null && !quote.isBlank();
            // A comment says something (about a quote, or the whole document); a suggestion replaces a quote with
            // something (possibly nothing — a deletion).
            if (suggestion ? !hasQuote || request.suggestion() == null || request.suggestion().equals(quote) : body.isEmpty()) {
                throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
            }
            if (!suggestion && request.suggestion() != null) {
                throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
            }
            int revision = request.revision() == null ? 0 : request.revision();
            if (revision > 0 && revisionRepository.findByWorkspaceIdAndTaskIdAndNumber(task.getWorkspaceId(), taskId, revision).isEmpty()) {
                throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
            }
            row.kind(kind).revision(revision);
            if (hasQuote) {
                row.quote(quote).quotePrefix(request.quotePrefix()).quoteSuffix(request.quoteSuffix()).quoteStart(request.quoteStart());
            }
            if (suggestion) {
                row.suggestion(request.suggestion());
            }
        }
        LocalDateTime now = LocalDateTime.now(clock);
        TaskDocumentComment saved = commentRepository.save(row.createdAt(now).updatedAt(now).build());
        return toResponse(saved, callerUserId, canEdit(ctx, callerUserId), people(List.of(callerUserId)));
    }

    @Override
    @Transactional
    public DocumentCommentResponse setStatus(String callerUserId, String taskId, String commentId, String status) {
        TaskAccessGuard.TaskContext ctx = write(callerUserId, taskId);
        TaskDocumentComment comment = find(ctx.task(), commentId);
        if (comment.getParentId() != null) {
            throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
        }
        boolean canEdit = canEdit(ctx, callerUserId);
        boolean isSuggestion = TaskDocumentComment.SUGGESTION.equals(comment.getKind());
        switch (status) {
            case TaskDocumentComment.RESOLVED, TaskDocumentComment.OPEN -> {
                // Resolving is for remarks; a suggestion is closed by a decision. Reopening a decided suggestion
                // would say the change was undone, which it wasn't — refused.
                if (isSuggestion) {
                    throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
                }
                if (!canEdit && !callerUserId.equals(comment.getAuthorId())) {
                    throw new AppException(ErrorCode.TASK_DOCUMENT_EDIT_DENIED);
                }
            }
            case TaskDocumentComment.ACCEPTED, TaskDocumentComment.REJECTED -> {
                if (!isSuggestion || !TaskDocumentComment.OPEN.equals(comment.getStatus())) {
                    throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
                }
                if (!canEdit) {
                    throw new AppException(ErrorCode.DOCUMENT_SUGGESTION_DECIDE_DENIED);
                }
            }
            default -> throw new AppException(ErrorCode.DOCUMENT_COMMENT_INVALID);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        boolean open = TaskDocumentComment.OPEN.equals(status);
        comment.setStatus(status);
        comment.setResolvedById(open ? null : callerUserId);
        comment.setResolvedAt(open ? null : now);
        comment.setUpdatedAt(now);
        TaskDocumentComment saved = commentRepository.save(comment);
        return toResponse(saved, callerUserId, canEdit, people(List.of(Objects.toString(saved.getAuthorId(), ""), callerUserId)));
    }

    @Override
    @Transactional
    public void deleteComment(String callerUserId, String taskId, String commentId) {
        TaskAccessGuard.TaskContext ctx = write(callerUserId, taskId);
        TaskDocumentComment comment = find(ctx.task(), commentId);
        if (!callerUserId.equals(comment.getAuthorId())) {
            throw new AppException(ErrorCode.DOCUMENT_COMMENT_NOT_AUTHOR);
        }
        commentRepository.delete(comment);
    }

    /* ---- access ---- */

    /** A member of the task's workspace, the task a document, staff access allowed by the plan. */
    private TaskAccessGuard.TaskContext read(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = TaskAccessGuard.resolveContext(
                taskRepository, workspaceMemberRepository, callerUserId, taskId, WorkspaceRole.MEMBER);
        if (ctx.task().getKind() != TaskKind.DOCUMENT) {
            throw new AppException(ErrorCode.TASK_NOT_DOCUMENT);
        }
        startGate.requireOpen(ctx, callerUserId);
        workspace(ctx.task()).ifPresent(w -> entitlementsService.assertStaffAccessAllowed(w.getProfileId()));
        return ctx;
    }

    /** {@link #read} plus an active workspace and the plan's write lock. */
    private TaskAccessGuard.TaskContext write(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext ctx = TaskAccessGuard.resolveContext(
                taskRepository, workspaceMemberRepository, callerUserId, taskId, WorkspaceRole.MEMBER);
        if (ctx.task().getKind() != TaskKind.DOCUMENT) {
            throw new AppException(ErrorCode.TASK_NOT_DOCUMENT);
        }
        startGate.requireOpen(ctx, callerUserId);
        Workspace workspace = workspace(ctx.task()).orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return ctx;
    }

    /** The same people who may edit the text (VX-D26): workspace admins and whoever holds the task now. */
    private static boolean canEdit(TaskAccessGuard.TaskContext ctx, String callerUserId) {
        return ctx.isAdmin() || callerUserId.equals(ctx.task().getAssigneeId());
    }

    private TaskDocumentComment find(Task task, String commentId) {
        return commentRepository.findByIdAndWorkspaceIdAndTaskId(commentId, task.getWorkspaceId(), task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.DOCUMENT_COMMENT_NOT_FOUND));
    }

    private java.util.Optional<Workspace> workspace(Task task) {
        return task.getWorkspaceId() == null ? java.util.Optional.empty() : workspaceRepository.findById(task.getWorkspaceId());
    }

    /* ---- mapping ---- */

    private Map<String, TaskDocumentResponse.Person> people(Collection<String> ids) {
        Set<String> wanted = new HashSet<>(ids);
        wanted.remove(null);
        wanted.remove("");
        if (wanted.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(wanted).stream()
                .collect(Collectors.toMap(User::getId, TaskDocumentReviewServiceImpl::person, (a, b) -> a));
    }

    private static TaskDocumentResponse.Person person(User u) {
        String name = u.getDisplayName() != null && !u.getDisplayName().isBlank() ? u.getDisplayName() : u.getUsername();
        return new TaskDocumentResponse.Person(u.getId(), name, u.getAvatarUrl());
    }

    private static DocumentRevisionResponse toResponse(TaskDocumentRevision r, boolean withHtml,
                                                       Map<String, TaskDocumentResponse.Person> people) {
        return new DocumentRevisionResponse(r.getNumber(), withHtml ? r.getHtml() : null, r.getCreatedAt(),
                r.getCreatedById() == null ? null : people.get(r.getCreatedById()));
    }

    private static DocumentCommentResponse toResponse(TaskDocumentComment c, String callerUserId, boolean canEdit,
                                                      Map<String, TaskDocumentResponse.Person> people) {
        Function<String, TaskDocumentResponse.Person> who = id -> id == null ? null : people.get(id);
        boolean topLevel = c.getParentId() == null;
        boolean suggestion = TaskDocumentComment.SUGGESTION.equals(c.getKind());
        boolean isAuthor = callerUserId.equals(c.getAuthorId());
        return new DocumentCommentResponse(c.getId(), c.getParentId(), c.getKind(), c.getRevision(), c.getQuote(),
                c.getQuotePrefix(), c.getQuoteSuffix(), c.getQuoteStart(), c.getSuggestion(), c.getBody(), c.getStatus(),
                who.apply(c.getAuthorId()), who.apply(c.getResolvedById()), c.getResolvedAt(), c.getCreatedAt(),
                topLevel && !suggestion && (canEdit || isAuthor),
                topLevel && suggestion && canEdit && TaskDocumentComment.OPEN.equals(c.getStatus()),
                isAuthor);
    }
}
