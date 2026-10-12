package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spec v2 §7.2 T2 / V5a — see {@link ClientFeedbackReopenService}. The move is V5's ("as if the client pressed Request
 * changes"): A5 → A6 under a version CAS, the deadline kept (R3'), {@code clientReview = CHANGES}; the client's notes stay
 * where they are, as comments. One history row (CLIENT_SILENCE, T2, the cut and version of the last comment) and one
 * notice to editor + managers per window — the CAS makes the move happen once.
 *
 * <p>Races (§15 "Hẹn giờ T2 đến đúng lúc khách bấm", R7/R8): the client's click and the timer both CAS on the task's
 * version, so one wins. If the click won, this side finds the window closed and writes one skip row keyed by the comment
 * that set the timer; if the timer won, V5 finds A6 and records its own ALREADY_IN_STATE row.
 *
 * <p>Client-facing messages ("we received your notes") belong to the client-channel wave (W5-D): this side publishes ONE
 * {@link ClientDecisionEvent} per reopen, naming every client whose comments made up the window (W5-A).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientFeedbackReopenServiceImpl implements ClientFeedbackReopenService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private static final String CLIENT_REVIEW_AWAITING = "AWAITING";
    private static final String CLIENT_REVIEW_CHANGES = "CHANGES";
    /** Same budget as the READY flips: a concurrent title edit also bumps the version. */
    private static final int FLIP_ATTEMPTS = 3;
    /** §11: times shown to staff are Vietnam time. */
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    static final String TITLE = "The client left feedback — the task reopened for changes";

    private final ClientFeedbackWindows windows;
    private final ShareLinkRepository shareLinkRepository;
    private final TaskRepository taskRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final AutomationSwitches automationSwitches;
    private final TaskStatusRecorder taskStatusRecorder;
    private final TaskManagerResolver taskManagerResolver;
    private final ReviewStaffNotifier staffNotifier;
    // W5-A: the reopen is a client decision of its own — one event for the client messages (W5-D).
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public List<Window> dueWindows(int limit) {
        LocalDateTime now = LocalDateTime.now(clock);
        return windows.due(now, now.minus(REOPEN_DELAY), limit);
    }

    @Override
    @Transactional
    public boolean reopen(Window due) {
        Task task = taskRepository.findByIdAndWorkspaceId(due.taskId(), due.workspaceId()).orElse(null);
        if (task == null) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (!automationSwitches.of(task.getWorkspaceId()).t2Effective()) {
            // R12: T2 (or C2) went off after the job read the window — the timer is cancelled, and the history says why.
            taskStatusRecorder.skipped(row(task.getStatus(), due).reason(cancelledReason(due)).build(),
                    SkipReason.SWITCH_OFF);
            return false;
        }
        // Re-read inside this transaction: the client may have clicked, a manager moved the task, a link was revoked...
        Window current = windows.open(task.getId(), now).orElse(null);
        if (current == null) {
            recordCancelled(task, due);
            return false;
        }
        if (current.lastCommentAt().isAfter(now.minus(REOPEN_DELAY))) {
            // A newer client comment restarted the 30 minutes since the job's read: not due — the job comes back.
            return false;
        }

        for (int attempt = 1; attempt <= FLIP_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                task = taskRepository.findByIdAndWorkspaceId(due.taskId(), due.workspaceId()).orElse(null);
                if (task == null) {
                    return false;
                }
                if (!stillWaitingOnClient(task)) {
                    // Lost to a client click or a manager: one wins, the other is skipped quietly — and recorded (R8).
                    recordCancelled(task, due);
                    return false;
                }
            }
            // R3': the deadline stays; the CAS on the version is the R7 guard against the client's own click.
            int updated = taskRepository.casUpdateStatus(task.getId(), TaskStatusCatalog.REVIEW_A6, task.getDeadline(),
                    Boolean.TRUE.equals(task.getIsArchived()), task.getProductLink(), task.getVersion());
            if (updated == 1) {
                reopened(task, current, now);
                return true;
            }
            log.info("T2: lost the CAS {} time(s) reopening taskId={} — reading again", attempt, task.getId());
        }
        log.warn("T2: gave up after {} lost CAS reopening taskId={}", FLIP_ATTEMPTS, due.taskId());
        taskStatusRecorder.skipped(row(task.getStatus(), due).reason(cancelledReason(due)).build(),
                SkipReason.LOST_OPTIMISTIC_LOCK);
        return false;
    }

    /** The move is done: its row (flushed before the bulk update below — F17-1), the client mark, then the notice. */
    private void reopened(Task task, Window window, LocalDateTime now) {
        taskStatusRecorder.changed(row(TaskStatusCatalog.REVIEW_A5, window)
                .reason("Auto: reopened after new feedback (last client comment " + vietnamTime(window.lastCommentAt())
                        + ", fired " + vietnamTime(now) + ")")
                .build());
        taskRepository.settleGuestClientReview(task.getId(), CLIENT_REVIEW_CHANGES, TaskStatusCatalog.TERMINAL);
        // After the bulk update above (F17-1): the event registry rows are JPA inserts it would have dropped.
        publishReopen(task, window, now);
        notifyStaff(task, window, now);
        AUDIT_LOG.info("event=REVIEW_TASK_REOPENED_AFTER_CLIENT_FEEDBACK taskId={} workspaceId={} lastCommentId={}",
                task.getId(), task.getWorkspaceId(), window.commentId());
    }

    /**
     * The window closed between the job's read and now. One row per window (keyed by the comment that set the timer),
     * naming what closed it: a closed task (R1), the client's Request changes (already A6), another move, or — still at
     * A5 — the client's Approve, a revoked link or deleted comments.
     */
    private void recordCancelled(Task task, Window due) {
        String status = task.getStatus();
        SkipReason why = Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(status)
                ? SkipReason.TASK_CLOSED
                : TaskStatusCatalog.REVIEW_A6.equals(status) ? SkipReason.ALREADY_IN_STATE
                : !TaskStatusCatalog.REVIEW_A5.equals(status) ? SkipReason.NOT_A_VALID_PREDECESSOR
                : SkipReason.OTHER;
        taskStatusRecorder.skipped(row(status, due).reason(cancelledReason(due)).build(), why);
    }

    private static boolean stillWaitingOnClient(Task task) {
        return TaskStatusCatalog.REVIEW_A5.equals(task.getStatus()) && !Boolean.TRUE.equals(task.getIsArchived())
                && CLIENT_REVIEW_AWAITING.equals(task.getClientReview());
    }

    /** §14: set off by the client's silence, moved by the system under T2, the last comment's cut and version. */
    private TaskStatusChange.TaskStatusChangeBuilder row(String from, Window window) {
        Integer versionNumber = window.versionId() == null ? null
                : versionRepository.findById(window.versionId()).map(ReviewVersion::getVersionNumber).orElse(null);
        return TaskStatusChange.builder()
                .taskId(window.taskId())
                .from(from)
                .to(TaskStatusCatalog.REVIEW_A6)
                .trigger(TaskStatusHistory.Trigger.CLIENT_SILENCE)
                .switchCode(TaskStatusHistory.SwitchCode.T2)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                .source(TaskStatusHistory.Source.SYSTEM)
                .assetId(window.assetId())
                .versionId(window.versionId())
                .versionNumber(versionNumber)
                // R8: one skip row per window — the comment that set the timer is the window's identity.
                .eventKey(window.commentId());
    }

    private String cancelledReason(Window window) {
        return "Auto: reopen after new feedback cancelled (last client comment " + vietnamTime(window.lastCommentAt())
                + ", due " + vietnamTime(window.firesAt()) + ")";
    }

    /**
     * §11 "Khách yêu cầu sửa (V5 hoặc T2)" (11-8): editor + managers (§3), once each (11-G2), in-app with the task to open —
     * the agency's "client feedback received" row decides, as for V5. Times in Vietnam time (11-G4). Written after commit;
     * a failed notice never undoes the reopen (§15).
     */
    private void notifyStaff(Task task, Window window, LocalDateTime now) {
        try {
            List<String> recipients = new ArrayList<>();
            if (task.getAssigneeId() != null) {
                recipients.add(task.getAssigneeId());
            }
            recipients.addAll(taskManagerResolver.managersOf(task));
            Integer number = versionNumber(window);
            String cut = number == null ? "the version sent" : "v" + number;
            String body = "The client left comments on " + cut + " of " + StaffNoticeText.quoted(task.getTitle())
                    + " (last comment " + StaffNoticeText.vietnamTime(window.lastCommentAt(), clock.getZone())
                    + ") without pressing Request changes. The task moved to "
                    + xyz.hustlytasker.task.util.TaskStatusNotices.staffLabel(TaskStatusCatalog.REVIEW_A6) + " automatically ("
                    + StaffNoticeText.vietnamTime(now, clock.getZone()) + ", T2).";
            staffNotifier.send(ReviewStaffNotifier.without(recipients, null).stream()
                    .map(userId -> ReviewStaffNotifier.Notice.builder()
                            .userId(userId)
                            .type(NotificationType.VIDEO_CHANGES_REQUESTED)
                            .title(TITLE)
                            .body(body)
                            .taskId(task.getId())
                            .actorId(null)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(task.getProfileId())
                            .build())
                    .toList());
        } catch (RuntimeException e) {
            log.error("T2: could not queue the reopen notices for taskId={}", task.getId(), e);
        }
    }

    /**
     * W5-A — the reopen as a client decision ({@link ClientDecisionEvent}, source CLIENT_SILENCE): ONE event per window, naming
     * every client whose comments made it up (AC31: one client message each for the whole window), keyed by the comment that
     * set the timer. Never fails the reopen: a problem here is logged.
     */
    private void publishReopen(Task task, Window window, LocalDateTime now) {
        try {
            List<ClientDecisionEvent.Client> clients = windows.commenters(task.getId(), window.lastCommentAt(), now).stream()
                    .map(c -> new ClientDecisionEvent.Client(c.guestSessionId(), c.name(), c.email()))
                    .toList();
            String clientLink = shareLinkRepository
                    .findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(task.getWorkspaceId(),
                            task.getId(), SharesServiceImpl.PRIMARY_SHARE_NAME).stream()
                    .findFirst().map(ShareLink::getId).orElse(null);
            eventPublisher.publishEvent(new ClientDecisionEvent(task.getWorkspaceId(), task.getId(), window.assetId(),
                    window.versionId(), versionNumber(window), ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                    ClientDecisionEvent.Source.CLIENT_SILENCE, clients, clientLink, null, window.commentId(), true,
                    TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, false,
                    now.atZone(clock.getZone()).toInstant()));
        } catch (RuntimeException e) {
            log.error("T2: could not publish the reopen of taskId={} for the client messages", task.getId(), e);
        }
    }

    private Integer versionNumber(Window window) {
        return window.versionId() == null ? null
                : versionRepository.findById(window.versionId()).map(ReviewVersion::getVersionNumber).orElse(null);
    }

    /** Server wall time → "14:05" in Vietnam (§11). */
    private String vietnamTime(LocalDateTime serverTime) {
        return serverTime.atZone(clock.getZone()).withZoneSameInstant(TaskDeadlines.ZONE).format(HH_MM);
    }

    // ================================================================================ the client's page (§12)

    @Override
    @Transactional(readOnly = true)
    public Map<String, Instant> reopensAt(Collection<String> taskIds) {
        Map<String, Instant> out = new LinkedHashMap<>();
        if (taskIds == null || taskIds.isEmpty()) {
            return out;
        }
        windows.open(taskIds, LocalDateTime.now(clock)).forEach((taskId, window) ->
                out.put(taskId, window.firesAt().atZone(clock.getZone()).toInstant()));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Instant reopensAtForGuestComment(String shareSlug, String versionId) {
        if (shareSlug == null || versionId == null) {
            return null;
        }
        ShareLink share = shareLinkRepository.findBySlug(shareSlug).orElse(null);
        if (share == null || !SharesServiceImpl.isTaskClientLink(share)) {
            // §7.2 T2 step 6: a staff-made link's viewer is not the client — their notes reopen nothing, so no promise.
            return null;
        }
        String taskId = versionRepository.findById(versionId)
                .flatMap(v -> assetRepository.findById(v.getAssetId()))
                .map(ReviewAsset::getTaskId)
                .orElse(null);
        return taskId == null || !taskId.equals(share.getTaskId()) ? null : reopensAt(List.of(taskId)).get(taskId);
    }
}
