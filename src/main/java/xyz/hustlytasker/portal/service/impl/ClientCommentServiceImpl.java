package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.response.PortalCommentResponse;
import xyz.hustlytasker.portal.entity.CommentVisibility;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.entity.TaskCommentReaction;
import xyz.hustlytasker.portal.repository.TaskCommentReactionRepository;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.portal.service.ClientCommentService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalCommentNotifier;
import xyz.hustlytasker.portal.util.PortalScopedTaskResolver;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.entity.Task;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * F09 C5. Xem javadoc {@link ClientCommentService}.
 */
@Service
@RequiredArgsConstructor
public class ClientCommentServiceImpl implements ClientCommentService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final PortalScopedTaskResolver taskResolver;
    private final TaskCommentRepository commentRepository;
    private final TaskCommentReactionRepository reactionRepository;
    private final Clock clock;
    // Catalogue [ADD-11] b: a client's comment reaches the task's editor and managers (after commit).
    private final PortalCommentNotifier commentNotifier;

    @Override
    @Transactional(readOnly = true)
    public List<PortalCommentResponse> listComments(ShareLinkScope scope, String taskId) {
        Task task = taskResolver.resolve(scope, taskId);
        List<TaskComment> comments = commentRepository
                .findByTaskIdAndVisibilityAndDeletedFalseOrderByCreatedAtAsc(task.getId(), CommentVisibility.CLIENT);
        return toResponses(comments);
    }

    @Override
    @Transactional
    public PortalCommentResponse postComment(ShareLinkScope scope, String taskId, String rawBody, String parentId) {
        Task task = taskResolver.resolve(scope, taskId);
        requireCommenting(scope);

        String body = PortalTextSanitizer.sanitizeClientText(rawBody);
        if (body == null) {
            throw new AppException(ErrorCode.PORTAL_COMMENT_BODY_REQUIRED);
        }

        // OC A4 (OPEN_ITEMS N47-4): guard của đường nhân viên (TaskCommentActionsServiceImpl.create) cộng thêm vế
        // visibility — khách chỉ thấy comment CLIENT, nên chỉ được trả lời comment CLIENT. Một mã cho mọi nhánh (id rác,
        // task khác, đã xoá, INTERNAL): tách ra là cho khách dò được comment nội bộ nào tồn tại.
        if (parentId != null) {
            commentRepository.findById(parentId)
                    .filter(p -> !p.isDeleted() && p.getTaskId().equals(task.getId())
                            && p.getVisibility() == CommentVisibility.CLIENT)
                    .orElseThrow(() -> new AppException(ErrorCode.PORTAL_TASK_COMMENT_PARENT_INVALID));
        }

        TaskComment comment = commentRepository.saveAndFlush(TaskComment.builder()
                .taskId(task.getId())
                .authorType("CLIENT")
                .authorUserId(null)
                .viaShareLinkId(scope.shareLinkId())
                .clientId(scope.rootClientId())
                .visibility(CommentVisibility.CLIENT)
                .body(body)
                .deleted(false)
                .createdAt(LocalDateTime.now(clock))
                .parentId(parentId)
                .build());

        AUDIT_LOG.info("event=PORTAL_TASK_COMMENT_POSTED taskId={} shareLinkId={} commentId={}",
                task.getId(), scope.shareLinkId(), comment.getId());

        // Last step: the staff notices are worked out and written once this comment committed — never undoing it. Ids only
        // (UX core-flow BE-FU, CO-22): the listener reads the comment, the task and the client's name back.
        commentNotifier.posted(task, comment.getId(), scope.profileId());

        return toResponse(comment, Map.of());
    }

    @Override
    @Transactional
    public void toggleReaction(ShareLinkScope scope, String commentId, String emoji) {
        TaskComment comment = commentRepository.findById(commentId)
                .filter(c -> !c.isDeleted() && c.getVisibility() == CommentVisibility.CLIENT)
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE));
        // Comment thuộc một Task ngoài phạm vi token phải KHÔNG phân biệt được với comment không tồn
        // tại — cùng nguyên tắc uniform failure msg#18, áp dụng cho một tài nguyên mà sequence không vẽ.
        taskResolver.resolve(scope, comment.getTaskId());
        requireCommenting(scope);

        boolean added = reactionRepository.findByCommentIdAndViaShareLinkIdAndEmoji(commentId, scope.shareLinkId(), emoji)
                .map(existing -> {
                    reactionRepository.delete(existing);
                    return false;
                })
                .orElseGet(() -> {
                    reactionRepository.saveAndFlush(TaskCommentReaction.builder()
                            .commentId(commentId)
                            .emoji(emoji)
                            .userId(null)
                            .viaShareLinkId(scope.shareLinkId())
                            .createdAt(LocalDateTime.now(clock))
                            .build());
                    return true;
                });

        // Phát hiện thiếu lúc dựng bảng rule×path Giai đoạn F (2026-08-27): postComment (cùng service,
        // cùng người gọi ẩn danh) ghi audit, toggleReaction thì không — cùng hình dạng lỗi F04-12 (một
        // path của một rule có audit, path anh em thì thiếu).
        AUDIT_LOG.info("event=PORTAL_TASK_REACTION_TOGGLED commentId={} shareLinkId={} emoji={} added={}",
                commentId, scope.shareLinkId(), emoji, added);
    }

    private List<PortalCommentResponse> toResponses(List<TaskComment> comments) {
        if (comments.isEmpty()) {
            return List.of();
        }
        Map<String, Map<String, Long>> reactionsByComment = reactionRepository
                .findByCommentIdIn(comments.stream().map(TaskComment::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(TaskCommentReaction::getCommentId,
                        Collectors.groupingBy(TaskCommentReaction::getEmoji, Collectors.counting())));
        return comments.stream()
                .map(c -> toResponse(c, reactionsByComment.getOrDefault(c.getId(), Map.of())))
                .toList();
    }

    private PortalCommentResponse toResponse(TaskComment c, Map<String, Long> reactions) {
        return PortalCommentResponse.builder()
                .id(c.getId())
                .taskId(c.getTaskId())
                .authorType(c.getAuthorType())
                .clientId(c.getClientId())
                .body(c.getBody())
                .createdAt(c.getCreatedAt())
                .editedAt(c.getEditedAt())
                .parentId(c.getParentId())
                .reactions(reactions)
                .build();
    }

    /**
     * VX-D28: a Viewer link reads the thread but doesn't write to it. Checked after the task is resolved, so a task
     * outside the link still fails the same way it always has (uniform failure) before this says anything.
     */
    private static void requireCommenting(ShareLinkScope scope) {
        if (!scope.allowVideoComments()) {
            throw new AppException(ErrorCode.PORTAL_COMMENT_NOT_ALLOWED);
        }
    }
}
