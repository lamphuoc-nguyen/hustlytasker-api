package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.event.PortalDecisionNotificationEvent;
import xyz.hustlytasker.portal.service.ClientDecisionService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalDecisionNotifier;
import xyz.hustlytasker.portal.util.PortalDerive;
import xyz.hustlytasker.portal.util.PortalScopedTaskResolver;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusNotices;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * F09 C2/C3, rewritten for spec v2 (W1-B): the portal's client decisions follow V5/V8 exactly like the {@code /r/} link.
 * Xem javadoc {@link ClientDecisionService} cho các bất biến của cụm.
 *
 * <ul>
 *   <li><b>Approve (V8, §9.5, §16)</b> — records the decision only: {@code clientReview = APPROVED}, {@code clientReviewedAt};
 *       the task stays at A5 for an admin to confirm Hoàn tất (V9). No status move, no deadline change, no payroll lock, no
 *       completion email. It used to move A5 straight to Hoàn tất and lock the editor's pay with no admin.</li>
 *   <li><b>Request changes (V5, §9.3, C2)</b> — the note is always saved ({@code clientFeedback}) and the editor + managers
 *       told. With C2 on: A5 → A6; a task an admin moved elsewhere (AC12) → Revision; A6/A7 stay (AC11). Hoàn tất never
 *       moves (R1, AC17). The deadline is never touched (R3'). With C2 off: {@code clientReview = CHANGES}, no move.</li>
 * </ul>
 * Every decision writes one status-history row (§14): CHANGED when the task moved, SKIPPED with the reason otherwise.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientDecisionServiceImpl implements ClientDecisionService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final PortalScopedTaskResolver taskResolver;
    private final TaskRepository taskRepository;
    // Spec v2 §14: one history row per decision (PORTAL, client), written in the decision's transaction.
    private final TaskStatusRecorder taskStatusRecorder;
    private final ClientRepository clientRepository;
    // Spec v2 §7.4 C2 — read per decision, so a saved switch acts from the next click (§7.1).
    private final AutomationSwitches automationSwitches;
    private final PortalDecisionNotifier decisionNotifier;
    // W5-A: who the client was, for the client messages — the link's verified notify email.
    private final xyz.hustlytasker.portal.repository.ClientShareLinkRepository clientShareLinkRepository;
    // UX core-flow B2: the staff-side record of each Request changes note (review owns the table; this is its port).
    private final xyz.hustlytasker.review.portal.ClientNoteRecorder clientNoteRecorder;
    private final Clock clock;

    @Override
    @Transactional
    public void approveDeliverable(ShareLinkScope scope, String taskId) {
        requireCanApprove(scope);
        Task task = taskResolver.resolve(scope, taskId);
        assertEligibleForApproval(task);

        int updated = taskRepository.casApproveByClient(
                task.getId(),
                PortalDerive.CLIENT_REVIEW_APPROVED,
                LocalDateTime.now(clock),
                task.getVersion(),
                TaskStatusCatalog.REVIEW_A5);
        if (updated == 0) {
            // msg#22 — ai đó vừa đổi dưới chân (admin huỷ / bản dựng mới đè). KHÔNG phải lỗi của khách.
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        // §14 "ghi cả khi KHÔNG đổi": V8 is a decision that by design leaves the task where it is — the row says the client
        // approved and the task waits at A5 for an admin, so nobody reads the missing move as a lost one.
        taskStatusRecorder.skipped(clientChange(scope, task)
                .to(TaskStatusCatalog.REVIEW_A5)
                // Shown to managers as written (§14): English, statuses by their UI labels (W7).
                .reason("Client approved on the portal. Stays at " + TaskStatusNotices.staffLabel(TaskStatusCatalog.REVIEW_A5)
                        + " until an admin marks it " + TaskStatusNotices.staffLabel(TaskStatusCatalog.COMPLETED) + ".")
                .build(), SkipReason.ALREADY_IN_STATE);

        // 11-9 (W5-A): ONE event — staff told after commit ("open the task to mark it Completed"), the client message later.
        decisionNotifier.decided(task, decision(scope, PortalDecisionNotificationEvent.Decision.APPROVED,
                task.getStatus(), task.getStatus(), false, false));
        AUDIT_LOG.info("event=PORTAL_TASK_CLIENT_APPROVED taskId={} shareLinkId={} clientId={}",
                task.getId(), scope.shareLinkId(), scope.rootClientId());
    }

    @Override
    @Transactional
    public void requestChanges(ShareLinkScope scope, String taskId, String rawFeedback) {
        requireCanApprove(scope);

        // msg#28-29 — sanitize TRƯỚC, kiểm rỗng SAU. Một chuỗi toàn khoảng trắng/thẻ HTML rỗng phải bị
        // chặn giống hệt chuỗi rỗng thật.
        String feedback = PortalTextSanitizer.sanitizeClientText(rawFeedback);
        if (feedback == null) {
            throw new AppException(ErrorCode.PORTAL_FEEDBACK_REQUIRED);
        }

        Task task = taskResolver.resolve(scope, taskId);
        assertEligibleForChanges(task);

        String from = task.getStatus();
        boolean closed = TaskStatusCatalog.TERMINAL.contains(from);
        String target = changesTarget(from);
        SkipReason skip = closed ? SkipReason.TASK_CLOSED
                : target.equals(from) ? SkipReason.ALREADY_IN_STATE
                : !mayMoveOnChanges(task) ? SkipReason.NOT_A_VALID_PREDECESSOR
                : !automationSwitches.c2(task.getWorkspaceId()) ? SkipReason.SWITCH_OFF
                : null;
        boolean moves = skip == null;

        // R1/AC17: on a closed task only the note is stored — its client mark and review time stay as they were.
        int updated = taskRepository.casRequestChangesByClient(
                task.getId(),
                moves ? target : from,
                closed ? task.getClientReview() : PortalDerive.CLIENT_REVIEW_CHANGES,
                feedback,
                closed ? task.getClientReviewedAt() : LocalDateTime.now(clock),
                task.getVersion(),
                from);
        if (updated == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        // UX core-flow B2 (V101): every saved note is also kept on the staff side, with the version the portal showed the
        // client and the date — in this transaction, so a note is never on the task without its record (or the reverse).
        // Task.clientFeedback above stays (compatibility): it is still the latest note.
        clientNoteRecorder.recordPortalNote(task.getWorkspaceId(), task.getId(), feedback, clientName(scope));

        TaskStatusChange change = clientChange(scope, task)
                .to(target)
                // V5: "the client's Request changes moves the task" is switch C2 (§7.4), on every path.
                .switchCode(TaskStatusHistory.SwitchCode.C2)
                .reason("Client requested changes on the portal")
                .build();
        if (moves) {
            taskStatusRecorder.changed(change);
        } else {
            taskStatusRecorder.skipped(change, skip);
        }

        // 11-8 (W5-A): ONE event after the state change — staff told after commit, the client's confirmation later (W5-D).
        decisionNotifier.decided(task, decision(scope, PortalDecisionNotificationEvent.Decision.CHANGES_REQUESTED, from,
                moves ? target : from, moves, closed || Boolean.TRUE.equals(task.getIsArchived())));
        AUDIT_LOG.info("event=PORTAL_TASK_CLIENT_CHANGES_REQUESTED taskId={} shareLinkId={} clientId={} from={} to={}",
                task.getId(), scope.shareLinkId(), scope.rootClientId(), from, moves ? target : from);
    }

    /**
     * §9.3 / V5 — where a request for changes would take the task: A5 → A6; inside the client round (A6/A7) it is already
     * being revised for the client, so A6 (no roll-back from A7); any other status the agency set by hand → the legacy
     * Revision (AC12). For a closed task this is only the "would have gone to" of its skip row.
     */
    private static String changesTarget(String status) {
        if (PortalDerive.CLIENT_ROUND_STATUSES.contains(status)) {
            return TaskStatusCatalog.REVIEW_A6;
        }
        return TaskStatusCatalog.REVISION;
    }

    /**
     * R2 + R4 — the valid predecessors of the move: A5 (V5), or an open status other than the client round with an editor on
     * it. A7 is not one (the fix is already done, "không lùi"), and a task in the queue has nobody to revise it — moving it to
     * Revision would break "has an assignee ⇔ not Đang đợi giao".
     */
    private static boolean mayMoveOnChanges(Task task) {
        String status = task.getStatus();
        if (TaskStatusCatalog.REVIEW_A5.equals(status)) {
            return true;
        }
        if (PortalDerive.CLIENT_ROUND_STATUSES.contains(status)) {
            return false;
        }
        return task.getAssigneeId() != null && !TaskStatusCatalog.WAITING_FOR_ASSIGN.equals(status);
    }

    /**
     * W5-A — the decision's facts for {@link PortalDecisionNotifier}: who the client was (the link, its client, the link's
     * notify email when VERIFIED — an unverified address is nobody's consent to be written to) and where the task went.
     */
    private PortalDecisionNotifier.Decision decision(ShareLinkScope scope, PortalDecisionNotificationEvent.Decision decision,
                                                     String fromStatus, String toStatus, boolean moved, boolean closed) {
        String clientName = scope.rootClientId() == null ? null
                : clientRepository.findByIdAndProfileId(scope.rootClientId(), scope.profileId()).map(Client::getName).orElse(null);
        String notifyEmail = scope.shareLinkId() == null ? null
                : clientShareLinkRepository.findById(scope.shareLinkId())
                        .filter(link -> link.getNotifyEmailVerifiedAt() != null)
                        .map(xyz.hustlytasker.portal.entity.ClientShareLink::getNotifyEmail)
                        .orElse(null);
        return new PortalDecisionNotifier.Decision(decision, scope.shareLinkId(), scope.rootClientId(), clientName,
                notifyEmail, fromStatus, toStatus, moved, closed);
    }

    /**
     * Spec v2 §14 — the portal link belongs to a client, not to a person, so "who" is the client's name (snapshot: it must
     * survive a rename or delete of the client). The CASes pin the status read here, so it is the true "from".
     */
    private TaskStatusChange.TaskStatusChangeBuilder clientChange(ShareLinkScope scope, Task task) {
        String clientName = clientName(scope);
        return TaskStatusChange.builder()
                .taskId(task.getId())
                .from(task.getStatus())
                .trigger(TaskStatusHistory.Trigger.PORTAL)
                .actorType(TaskStatusHistory.ActorType.CLIENT)
                .actorName(clientName);
    }

    /** The portal link's client by name (null when the link has none, or it is gone) — who "the client" was. */
    private String clientName(ShareLinkScope scope) {
        return scope.rootClientId() == null ? null
                : clientRepository.findByIdAndProfileId(scope.rootClientId(), scope.profileId()).map(Client::getName).orElse(null);
    }

    /** {@code ClientShareLink.canApprove=false} đóng CẢ HAI cụm — cùng lỗi uniform với token hỏng. */
    private void requireCanApprove(ShareLinkScope scope) {
        if (!scope.canApprove()) {
            throw new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
        }
    }

    /**
     * msg#19 rồi msg#20, ĐÚNG thứ tự đó (§0.2(2)): "đã duyệt" (Hoàn tất, hoặc khách đã APPROVED) trước "đúng pha". Pha là
     * {@link PortalDerive#DECISION_STATUSES} (A5) — tập riêng của portal, không phải CLIENT_FACING.
     */
    private void assertEligibleForApproval(Task task) {
        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())
                || PortalDerive.CLIENT_REVIEW_APPROVED.equals(task.getClientReview())) {
            throw new AppException(ErrorCode.PORTAL_TASK_ALREADY_APPROVED);
        }
        if (Boolean.TRUE.equals(task.getIsArchived()) || !PortalDerive.isClientFacingPhase(task.getStatus())) {
            throw new AppException(ErrorCode.PORTAL_TASK_NOT_AWAITING_REVIEW);
        }
    }

    /**
     * §9.3 — a request for changes is taken only on a task the agency put in front of the client
     * ({@link PortalDerive#wasSentToClient}); a Hoàn tất task that was never sent keeps msg#19's "already approved", every
     * other refusal is msg#20's "not awaiting your review" (cancelled/archived included).
     */
    private void assertEligibleForChanges(Task task) {
        boolean archived = Boolean.TRUE.equals(task.getIsArchived());
        if (PortalDerive.wasSentToClient(task.getStatus(), task.getClientReview(), archived)) {
            return;
        }
        if (!archived && TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
            throw new AppException(ErrorCode.PORTAL_TASK_ALREADY_APPROVED);
        }
        throw new AppException(ErrorCode.PORTAL_TASK_NOT_AWAITING_REVIEW);
    }
}
