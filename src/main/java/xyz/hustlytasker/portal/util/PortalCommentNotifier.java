package xyz.hustlytasker.portal.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.notification.service.StaffNotifier;
import xyz.hustlytasker.portal.entity.TaskComment;
import xyz.hustlytasker.portal.repository.TaskCommentRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Catalogue [ADD-11] (b) — every comment a client writes on a task in the client portal reaches the staff responsible for
 * it: the task's editor and its managers (§3 via {@link TaskManagerResolver}: the Manager, then the assigner, else every
 * active OWNER/ADMIN — so a task with no Manager, or one who left, still has someone who hears). Before this, the portal
 * saved the comment and told nobody.
 *
 * <p>Same shape as {@link PortalDecisionNotifier}: the comment publishes its facts in its own transaction, and the notices
 * are worked out and written after it committed (§15: a notice that fails never undoes the comment). One notice per person
 * (11-G2), English, with the task to open. The actor is the client — not a {@code User} — so nobody is excluded. VX-E18:
 * the agency's "Client feedback received" row decides, as it does for the client's other feedback.
 *
 * <p><b>UX core-flow BE-FU (CO-21, CO-22)</b> — the two fixes B3's {@code review.util.GuestCommentNotifier} got in BE-REVIEW:
 * <ul>
 *   <li><b>Only people still on the board.</b> Removing a member deletes their {@code WorkspaceMember} row but leaves them
 *       assigned to their tasks ({@code WorkspaceServiceImpl.removeMember}), so the editor is told only while they are an
 *       active member of the task's workspace — a member row and an account that is not LOCKED or CLIENT, the same "active
 *       member" {@link TaskManagerResolver} applies to the assigner. The managers come from the resolver, which already
 *       filters them, so they are still told.</li>
 *   <li><b>The event carries ids only.</b> The event registry keeps published events as JSON, so the comment text and the
 *       client's name are not copied into it: the listener reads the comment row (a comment deleted before then tells
 *       nobody), the task (its editor, managers and title as they are after commit) and the client's name.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortalCommentNotifier {

    /** Long enough to tell what the comment is about; the task's thread has the rest. */
    static final int EXCERPT_LENGTH = 140;

    private final ApplicationEventPublisher eventPublisher;
    private final TaskManagerResolver taskManagerResolver;
    private final StaffNotifier staffNotifier;
    private final ClientRepository clientRepository;
    private final TaskCommentRepository commentRepository;
    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;

    /**
     * What the after-commit listener needs: ids only (the event registry stores it as JSON and keeps it — no comment text,
     * no client name; the listener reads those back).
     *
     * @param linkProfileId the agency that owns the portal link, to read the comment's client by
     */
    public record ClientCommentPosted(String commentId, String taskId, String workspaceId, String linkProfileId) {
    }

    /** Publishes the comment (in the caller's transaction, after it was saved). Never throws into the comment. */
    public void posted(Task task, String commentId, String linkProfileId) {
        try {
            eventPublisher.publishEvent(new ClientCommentPosted(commentId, task.getId(), task.getWorkspaceId(), linkProfileId));
        } catch (RuntimeException e) {
            log.error("Portal comment: could not publish commentId={} of taskId={}", commentId, task.getId(), e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onComment(ClientCommentPosted event) {
        try {
            TaskComment comment = commentRepository.findById(event.commentId()).orElse(null);
            if (comment == null || comment.isDeleted() || !event.taskId().equals(comment.getTaskId())) {
                return;
            }
            Task task = taskRepository.findByIdAndWorkspaceId(event.taskId(), event.workspaceId()).orElse(null);
            if (task == null) {
                return;
            }
            boolean reply = comment.getParentId() != null;
            String client = clientName(comment.getClientId(), event.linkProfileId());
            String title = client + (reply ? " replied to a comment" : " left a comment");
            String body = client + (reply ? " replied on " : " commented on ") + StaffNoticeText.quoted(task.getTitle())
                    + " in the client portal: " + StaffNoticeText.quoted(excerpt(comment.getBody()));
            staffNotifier.send(recipients(task).stream()
                    .map(userId -> StaffNotice.builder()
                            .userId(userId)
                            .type(NotificationType.TASK_COMMENT)
                            .title(title)
                            .body(body)
                            .taskId(task.getId())
                            .actorId(null)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(task.getProfileId())
                            .build())
                    .toList());
        } catch (Exception e) {
            log.error("Portal comment: could not notify staff of commentId={} on taskId={}", event.commentId(),
                    event.taskId(), e);
        }
    }

    /** Editor first (while still an active member of the board), then managers; a person who is both gets one notice. */
    private Set<String> recipients(Task task) {
        Set<String> recipients = new LinkedHashSet<>();
        if (isActiveMember(task.getAssigneeId(), task.getWorkspaceId())) {
            recipients.add(task.getAssigneeId());
        }
        recipients.addAll(taskManagerResolver.managersOf(task));
        return recipients;
    }

    /**
     * Still on the board: a member row in the task's workspace and an account that is not LOCKED or CLIENT — the same
     * "active member" as {@link TaskManagerResolver} (a temporary lock after wrong passwords does not count).
     */
    private boolean isActiveMember(String userId, String workspaceId) {
        return userId != null && workspaceId != null
                && workspaceMemberRepository.existsByUserIdAndWorkspaceId(userId, workspaceId)
                && userRepository.findById(userId)
                        .filter(user -> user.getRole() != UserRole.LOCKED && user.getRole() != UserRole.CLIENT)
                        .isPresent();
    }

    private String clientName(Integer clientId, String linkProfileId) {
        String name = clientId == null || linkProfileId == null ? null
                : clientRepository.findByIdAndProfileId(clientId, linkProfileId).map(Client::getName).orElse(null);
        return name == null || name.isBlank() ? "The client" : name.trim();
    }

    /** The comment on one line, cut at {@link #EXCERPT_LENGTH} characters. */
    static String excerpt(String body) {
        String line = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        return line.length() <= EXCERPT_LENGTH ? line : line.substring(0, EXCERPT_LENGTH - 1).trim() + "…";
    }
}
