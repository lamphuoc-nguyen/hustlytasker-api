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
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskManagerResolver;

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

    /**
     * What the after-commit listener needs, as plain data (the event registry stores it as JSON).
     *
     * @param clientId  the portal link's client — its name is read after commit
     * @param linkProfileId the agency that owns the link, to read that client by
     * @param body      the saved (sanitized) comment
     */
    public record ClientCommentPosted(String commentId, String taskId, String workspaceId, String taskProfileId,
                                      String assigneeId, String assignedById, String managerId, String taskTitle,
                                      Integer clientId, String linkProfileId, String body, boolean reply) {
    }

    /** Publishes the comment (in the caller's transaction, after it was saved). Never throws into the comment. */
    public void posted(Task task, String commentId, Integer clientId, String linkProfileId, String body, boolean reply) {
        try {
            eventPublisher.publishEvent(new ClientCommentPosted(commentId, task.getId(), task.getWorkspaceId(),
                    task.getProfileId(), task.getAssigneeId(), task.getAssignedById(), task.getManagerId(), task.getTitle(),
                    clientId, linkProfileId, body, reply));
        } catch (RuntimeException e) {
            log.error("Portal comment: could not publish commentId={} of taskId={}", commentId, task.getId(), e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onComment(ClientCommentPosted event) {
        try {
            String client = clientName(event);
            String title = client + (event.reply() ? " replied to a comment" : " left a comment");
            String body = client + (event.reply() ? " replied on " : " commented on ") + StaffNoticeText.quoted(event.taskTitle())
                    + " in the client portal: " + StaffNoticeText.quoted(excerpt(event.body()));
            staffNotifier.send(recipients(event).stream()
                    .map(userId -> StaffNotice.builder()
                            .userId(userId)
                            .type(NotificationType.TASK_COMMENT)
                            .title(title)
                            .body(body)
                            .taskId(event.taskId())
                            .actorId(null)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(event.taskProfileId())
                            .build())
                    .toList());
        } catch (Exception e) {
            log.error("Portal comment: could not notify staff of commentId={} on taskId={}", event.commentId(),
                    event.taskId(), e);
        }
    }

    /** Editor first, then managers; a person who is both gets one notice. */
    private Set<String> recipients(ClientCommentPosted event) {
        Set<String> recipients = new LinkedHashSet<>();
        if (event.assigneeId() != null) {
            recipients.add(event.assigneeId());
        }
        recipients.addAll(taskManagerResolver.managersOf(event.workspaceId(), event.managerId(), event.assignedById()));
        return recipients;
    }

    private String clientName(ClientCommentPosted event) {
        String name = event.clientId() == null || event.linkProfileId() == null ? null
                : clientRepository.findByIdAndProfileId(event.clientId(), event.linkProfileId()).map(Client::getName)
                        .orElse(null);
        return name == null || name.isBlank() ? "The client" : name.trim();
    }

    /** The comment on one line, cut at {@link #EXCERPT_LENGTH} characters. */
    static String excerpt(String body) {
        String line = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        return line.length() <= EXCERPT_LENGTH ? line : line.substring(0, EXCERPT_LENGTH - 1).trim() + "…";
    }
}
