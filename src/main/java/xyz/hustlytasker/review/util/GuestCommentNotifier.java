package xyz.hustlytasker.review.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * UX core-flow B3 (owner decision D8) — a comment the client writes on the task's client review link ({@code /r/}) reaches
 * the staff responsible for the task: its editor and its managers ({@link TaskManagerResolver}: the Manager, then the
 * assigner, else every active OWNER/ADMIN). Before this, such a comment told nobody unless switch T2 later reopened the task.
 * T2 is untouched: its 30-minute reopen and its own notice still happen exactly as before, and this notice goes out whatever
 * T2 is set to.
 *
 * <p>Mirrors {@code portal.util.PortalCommentNotifier}: the comment publishes its facts in its own transaction; the notices are
 * worked out and written after it committed (§15: a notice that fails never undoes the comment). One notice per person
 * (11-G2), English, with the task to open. The actor is a guest, not a {@code User}, so nobody is excluded. In-app only:
 * the agency's "Client feedback received" row decides, and that row has no email channel — this never sends email. BE-FU
 * (CO-19): the notices are also marked {@code inAppOnly}, so a person's hourly/daily email digest leaves them out.
 *
 * <p>Only the task's client link counts (the caller checks it — {@code SharesServiceImpl.isTaskClientLink}, the rule T2
 * uses, §7.2 step 6): the guest of a link a staff member made for someone else is not the client.
 *
 * <p><b>Burst rule.</b> A client often leaves several notes in a row. A root comment is not announced when the same guest
 * session left another live root comment on the same version in the {@link #BURST_WINDOW} before it; a reply likewise when
 * the same session left another live reply there. Read from the comments table (no schema).
 *
 * <p><b>Only people still on the board</b> (BE-REVIEW): removing a member deletes their {@code WorkspaceMember} row but
 * leaves them assigned to their tasks ({@code WorkspaceServiceImpl.removeMember}), so the editor is told only while they
 * are an active member of the task's workspace — the same "active member" {@link TaskManagerResolver} applies to the
 * assigner (a member row, and an account that is not LOCKED or CLIENT). The managers come from the resolver, which
 * already filters them.
 *
 * <p><b>The event carries ids only</b> (BE-REVIEW): the event registry keeps published events, so the guest's name and
 * comment text are not copied into it; the listener reads them from the comment row (a deleted comment tells nobody).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GuestCommentNotifier {

    /** A comment this close after the same guest's previous one on the same version is part of the same burst. */
    public static final Duration BURST_WINDOW = Duration.ofMinutes(15);
    /** Long enough to tell what the comment is about; the review page has the rest. */
    static final int EXCERPT_LENGTH = 140;

    private final ApplicationEventPublisher eventPublisher;
    private final ReviewCommentRepository commentRepository;
    private final ReviewVersionRepository versionRepository;
    private final TaskRepository taskRepository;
    private final TaskManagerResolver taskManagerResolver;
    private final ReviewStaffNotifier staffNotifier;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final UserRepository userRepository;

    /**
     * What the after-commit listener needs: ids only (the event registry stores it as JSON and keeps it, so no guest name
     * and no comment text — the listener reads those from the comment row).
     */
    public record GuestCommentPosted(String commentId, String taskId, String workspaceId) {
    }

    /**
     * Publishes a guest's comment made through the task's client link (in the caller's transaction, after it was saved).
     * Never throws into the comment.
     */
    public void posted(String taskId, String workspaceId, ReviewComment comment) {
        try {
            eventPublisher.publishEvent(new GuestCommentPosted(comment.getId(), taskId, workspaceId));
        } catch (RuntimeException e) {
            log.error("Guest comment: could not publish commentId={} of taskId={}", comment.getId(), taskId, e);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onComment(GuestCommentPosted event) {
        try {
            ReviewComment comment = commentRepository.findById(event.commentId()).orElse(null);
            if (comment == null || comment.getDeletedAt() != null || comment.getCreatedAt() == null) {
                return;
            }
            if (partOfABurst(comment)) {
                return;
            }
            Task task = taskRepository.findByIdAndWorkspaceId(event.taskId(), event.workspaceId()).orElse(null);
            if (task == null) {
                return;
            }
            boolean reply = comment.getParentId() != null;
            String guest = guestName(comment.getGuestName());
            Integer versionNumber = comment.getVersionId() == null ? null
                    : versionRepository.findById(comment.getVersionId()).map(ReviewVersion::getVersionNumber).orElse(null);
            String title = guest + (reply ? " replied to a comment" : " left a comment");
            // A drawing or an image alone has no text: the sentence then ends at the link.
            String text = excerpt(comment.getBody());
            String body = guest + (reply ? " replied on " : " commented on ")
                    + (versionNumber == null ? "" : "v" + versionNumber + " of ")
                    + StaffNoticeText.quoted(task.getTitle()) + " on the client review link"
                    + (text.isEmpty() ? "." : ": " + StaffNoticeText.quoted(text));
            staffNotifier.send(recipients(task).stream()
                    .map(userId -> ReviewStaffNotifier.Notice.builder()
                            .userId(userId)
                            .type(NotificationType.TASK_COMMENT)
                            .title(title)
                            .body(body)
                            .taskId(task.getId())
                            .actorId(null)
                            .email(false)
                            // BE-FU (CO-19, D8 "no email"): not in anyone's hourly/daily digest either.
                            .inAppOnly(true)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(task.getProfileId())
                            .build())
                    .toList());
        } catch (Exception e) {
            log.error("Guest comment: could not notify staff of commentId={} on taskId={}", event.commentId(),
                    event.taskId(), e);
        }
    }

    /** The burst rule (class javadoc): an earlier live comment of the same kind, same session, same version, in the window. */
    private boolean partOfABurst(ReviewComment comment) {
        if (comment.getGuestSessionId() == null || comment.getVersionId() == null) {
            return false;
        }
        LocalDateTime at = comment.getCreatedAt();
        LocalDateTime since = at.minus(BURST_WINDOW);
        long earlier = comment.getParentId() != null
                ? commentRepository.countByVersionIdAndGuestSessionIdAndParentIdIsNotNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
                        comment.getVersionId(), comment.getGuestSessionId(), comment.getId(), since, at)
                : commentRepository.countByVersionIdAndGuestSessionIdAndParentIdIsNullAndDeletedAtIsNullAndIdNotAndCreatedAtBetween(
                        comment.getVersionId(), comment.getGuestSessionId(), comment.getId(), since, at);
        return earlier > 0;
    }

    /** Editor first (while still an active member of the board), then managers; a person who is both gets one notice. */
    private List<String> recipients(Task task) {
        List<String> recipients = new ArrayList<>();
        if (isActiveMember(task.getAssigneeId(), task.getWorkspaceId())) {
            recipients.add(task.getAssigneeId());
        }
        recipients.addAll(taskManagerResolver.managersOf(task));
        return ReviewStaffNotifier.without(recipients, null);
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

    private static String guestName(String name) {
        return name == null || name.isBlank() ? "The client" : name.strip();
    }

    /** The comment on one line, cut at {@link #EXCERPT_LENGTH} characters (same rule as the portal's comment notice). */
    static String excerpt(String body) {
        String line = body == null ? "" : body.replaceAll("\\s+", " ").trim();
        return line.length() <= EXCERPT_LENGTH ? line : line.substring(0, EXCERPT_LENGTH - 1).trim() + "…";
    }
}
