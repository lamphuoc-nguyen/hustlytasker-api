package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.clientchannel.api.ClientMessage;
import xyz.hustlytasker.clientchannel.api.ClientMessageKind;
import xyz.hustlytasker.clientchannel.api.ClientMessenger;
import xyz.hustlytasker.clientchannel.api.ClientRecipient;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.portal.PortalClientMessages;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.event.TaskCompletedEvent;
import xyz.hustlytasker.task.event.TaskFixConfirmedEvent;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Status automation v2 §11, client column (W5-D) — every message a CLIENT gets about a task, sent through the client
 * channels ({@link ClientMessenger}: email, WhatsApp, Slack — one delivery per person per channel per event) at the moments
 * W5-A publishes once each:
 * <table>
 *   <tr><th>Moment (event)</th><th>Message</th><th>To</th></tr>
 *   <tr><td>sent to the client — Approve &amp; send, T1, an admin's A5 move ({@link TaskSentToClientEvent})</td>
 *       <td>READY_FOR_REVIEW, one per person per SEND (a parent's 3 outputs = one)</td><td>everyone*</td></tr>
 *   <tr><td>Request changes on {@code /r/} ({@link ClientDecisionEvent}, REVIEW_LINK)</td><td>FEEDBACK_RECEIVED</td>
 *       <td>the client who pressed</td></tr>
 *   <tr><td>T2 reopen ({@link ClientDecisionEvent}, CLIENT_SILENCE)</td><td>FEEDBACK_SENT_TO_TEAM with the time
 *       (Vietnam) — one per client for the whole window (AC31)</td><td>every client whose comments made it</td></tr>
 *   <tr><td>Approve on {@code /r/}</td><td>APPROVAL_RECORDED</td><td>the client who pressed</td></tr>
 *   <tr><td>portal Request changes / Approve ({@link PortalClientMessages}, called by portal after commit)</td>
 *       <td>FEEDBACK_RECEIVED / APPROVAL_RECORDED</td><td>the portal link's verified notify email</td></tr>
 *   <tr><td>client-round fix confirmed, A6 → A7, by hand or T3 ({@link TaskFixConfirmedEvent})</td>
 *       <td>REVISED_PENDING_APPROVAL (AC37)</td><td>everyone*</td></tr>
 *   <tr><td>Completed on any path ({@link TaskCompletedEvent}) — only when the task was ever shown to the client</td>
 *       <td>COMPLETED</td><td>everyone*</td></tr>
 * </table>
 * *everyone = the task's live invited contacts + the verified subscribers of its cuts, a contact winning over a subscriber
 * with the same address ({@link ClientMessageAudience}). INVITE is sent by {@code crm} (W5-C).
 *
 * <p><b>Never breaks the action</b> (§15): every listener runs after the action committed, on the async executor (up to
 * contacts × 3 remote calls are not worth holding the manager's click), and catches everything. <b>R1</b>: a decision on a
 * closed task still gets its confirmation — this class never looks at whether the task moved. <b>Nothing internal</b>
 * (§4/§12): a message carries the task title, a CLIENT label ({@link TaskStatusCatalog#clientLabel}) and a link — never a
 * status name, a wage or a comment; the client channels' renderer drops any label that is not a client label.
 *
 * <p>Lives in {@code review}: it already owns the {@code /r/} subscribers, the share links and two of the moments, and may
 * depend on {@code task::event} and {@code clientchannel::api} without a cycle. The portal's decisions arrive through the
 * {@code review::portal} port the portal already depends on ({@code review} never reads {@code portal}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClientMessageListener implements PortalClientMessages {

    private final ClientMessenger clientMessenger;
    private final ClientMessageAudience audience;
    private final TaskRepository taskRepository;

    // ================================================================================ READY_FOR_REVIEW (11-6)

    /**
     * 11-6, client column — replaces the Vietnamese "Có bản mới" email that {@code ClientSendChain} used to send to the
     * subscribers of the sent cuts (W3-A): ONE message per person per send, to the invited contacts too.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSentToClient(TaskSentToClientEvent event) {
        try {
            Task task = taskOf(event.workspaceId(), event.taskId());
            if (task == null) {
                return;
            }
            String link = audience.reviewLink(event.shareSlug());
            send(message(task, ClientMessageKind.READY_FOR_REVIEW, TaskStatusCatalog.REVIEW_A5, link, null,
                            sendKey(event)),
                    audience.everyone(task.getId(), event.assetIds() == null ? List.of() : event.assetIds(), link));
        } catch (RuntimeException e) {
            log.error("W5-D: READY_FOR_REVIEW for taskId={} could not be sent", event.taskId(), e);
        }
    }

    // ================================================================================ FEEDBACK / APPROVAL (11-8, 11-9)

    /**
     * 11-8 / 11-9, client column — the confirmation to the client who decided on {@code /r/}, or (T2) to every client whose
     * comments reopened the task. Only a decision on the newest cut: one on an older cut is recorded on that cut alone,
     * the task and the team do not follow it (§9.3), so "we received it" would promise what nobody acts on.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onClientDecision(ClientDecisionEvent event) {
        try {
            if (!event.head() || event.taskId() == null) {
                return;
            }
            Task task = taskOf(event.workspaceId(), event.taskId());
            if (task == null) {
                return;
            }
            boolean silence = event.source() == ClientDecisionEvent.Source.CLIENT_SILENCE;
            ClientMessageKind kind = event.decision() == ClientDecisionEvent.Decision.APPROVED
                    ? ClientMessageKind.APPROVAL_RECORDED
                    : silence ? ClientMessageKind.FEEDBACK_SENT_TO_TEAM : ClientMessageKind.FEEDBACK_RECEIVED;
            String link = audience.reviewLinkOf(task.getWorkspaceId(), task.getId(), event.shareLinkId());
            List<String> cuts = ClientMessageAudience.plus(audience.liveCuts(task.getWorkspaceId(), task.getId()),
                    event.assetId());
            // AC31: T2 speaks for every client of the window at once — one key for the window (its last comment), so a
            // client who commented from two sessions, or is both a contact and a subscriber, hears once.
            String eventKey = (silence ? "t2:" : "decision:") + task.getId() + ":"
                    + (event.eventKey() != null ? event.eventKey() : millis(event.decidedAt()));
            String status = event.taskStatusAfter() != null ? event.taskStatusAfter() : task.getStatus();
            send(message(task, kind, status, link, event.decidedAt(), eventKey),
                    audience.actors(task.getId(), event.clients(), cuts, link));
        } catch (RuntimeException e) {
            log.error("W5-D: {} confirmation for taskId={} could not be sent", event.decision(), event.taskId(), e);
        }
    }

    /** 11-8 / 11-9 for the client portal — see {@link PortalClientMessages}. Runs on the portal listener's thread. */
    @Override
    public void decisionRecorded(PortalDecision decision) {
        try {
            if (decision == null || decision.taskId() == null || decision.notifyEmail() == null) {
                return;
            }
            Task task = taskOf(decision.workspaceId(), decision.taskId());
            if (task == null) {
                return;
            }
            ClientMessageKind kind = decision.approved()
                    ? ClientMessageKind.APPROVAL_RECORDED : ClientMessageKind.FEEDBACK_RECEIVED;
            // No /r/ link: the portal client works in the portal, whose link exists only in their own hands (hashed here).
            send(message(task, kind, task.getStatus(), null, null, decision.eventKey()),
                    audience.portalClient(task.getId(), decision.notifyEmail(), decision.unsubscribeUrl()));
        } catch (RuntimeException e) {
            log.error("W5-D: portal decision confirmation for taskId={} could not be sent",
                    decision == null ? null : decision.taskId(), e);
        }
    }

    // ================================================================================ REVISED_PENDING_APPROVAL (11-10)

    /** 11-10 / AC37, client column — the client-round fix is done (A6 → A7, Confirm fix done or T3), on any path. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onFixConfirmed(TaskFixConfirmedEvent event) {
        try {
            if (!event.clientRound()) {
                return; // A3 → A4 is the team's own round: the client never hears about it (§12)
            }
            Task task = taskOf(event.workspaceId(), event.taskId());
            if (task == null) {
                return;
            }
            String link = audience.reviewLinkOf(task.getWorkspaceId(), task.getId(), null);
            send(message(task, ClientMessageKind.REVISED_PENDING_APPROVAL, event.toStatus(), link, null,
                            "revised:" + task.getId() + ":" + millis(event.confirmedAt())),
                    audience.everyone(task.getId(), audience.liveCuts(task.getWorkspaceId(), task.getId()), link));
        } catch (RuntimeException e) {
            log.error("W5-D: REVISED_PENDING_APPROVAL for taskId={} could not be sent", event.taskId(), e);
        }
    }

    // ================================================================================ COMPLETED (11-11)

    /** 11-11, client column — Completed, on any path, ONLY when the task was ever put in front of the client. */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCompleted(TaskCompletedEvent event) {
        try {
            if (!event.exposedToClient()) {
                return;
            }
            Task task = taskOf(event.workspaceId(), event.taskId());
            if (task == null) {
                return;
            }
            String link = audience.reviewLinkOf(task.getWorkspaceId(), task.getId(), null);
            send(message(task, ClientMessageKind.COMPLETED, TaskStatusCatalog.COMPLETED, link, null,
                            "completed:" + task.getId() + ":" + millis(event.completedAt())),
                    audience.everyone(task.getId(), audience.liveCuts(task.getWorkspaceId(), task.getId()), link));
        } catch (RuntimeException e) {
            log.error("W5-D: COMPLETED for taskId={} could not be sent", event.taskId(), e);
        }
    }

    // ================================================================================ helpers

    private void send(ClientMessage message, List<ClientRecipient> recipients) {
        if (recipients.isEmpty()) {
            log.debug("W5-D: {} for taskId={} has nobody to reach", message.kind(), message.taskId());
            return;
        }
        clientMessenger.send(message, recipients);
    }

    /**
     * The message every recipient of one event shares. {@code status} becomes its CLIENT label (§4/§12 — "Ready for your
     * review", "In review", "Completed"...), never the internal name.
     */
    private static ClientMessage message(Task task, ClientMessageKind kind, String status, String link, Instant at,
                                         String eventKey) {
        return ClientMessage.builder()
                .kind(kind)
                .workspaceId(task.getWorkspaceId())
                .taskId(task.getId())
                .taskTitle(task.getTitle())
                .clientLabel(TaskStatusCatalog.clientLabel(status))
                .link(link)
                .at(at)
                .eventKey(eventKey)
                .build();
    }

    /**
     * One send: the task's version right after the send's CAS names it (every send bumps it once). An event from before
     * that field falls back to the link and the cuts that went — the same send can only be the same of both.
     */
    static String sendKey(TaskSentToClientEvent event) {
        if (event.taskVersion() != null) {
            return "ready:" + event.taskId() + ":v" + event.taskVersion();
        }
        List<String> what = event.versionIds() != null && !event.versionIds().isEmpty() ? event.versionIds()
                : event.assetIds() == null ? List.of() : event.assetIds();
        return "ready:" + event.taskId() + ":" + event.shareSlug() + ":" + String.join(",", what);
    }

    private Task taskOf(String workspaceId, String taskId) {
        if (taskId == null) {
            return null;
        }
        return taskRepository.findById(taskId)
                .filter(t -> workspaceId == null || Objects.equals(workspaceId, t.getWorkspaceId()))
                .orElse(null);
    }

    private static String millis(Instant at) {
        return at == null ? "0" : String.valueOf(at.toEpochMilli());
    }
}
