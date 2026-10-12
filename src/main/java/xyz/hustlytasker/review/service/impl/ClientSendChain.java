package xyz.hustlytasker.review.service.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.Builder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.repository.ShareLinkItemRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.TaskSyncService.ParentAdvance;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.ClientSender;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Spec v2 §9.4 — "Approve &amp; send", the ONE chain that puts work in front of the client (W3-A). Three ways in, one
 * chain:
 * <ul>
 *   <li>the review page's button ({@link #approveAndSend}, V4) — the cut on screen, or the whole parent when every other
 *       output is already approved;</li>
 *   <li>switch T1 ({@link #advanceParent}, V4a) — the last output of a parent approved by someone who may send;</li>
 *   <li>an admin's free move into A5 ({@link #sendOnStatusMove}: status menu, drag, bulk, MCP) — the task's finished
 *       cuts.</li>
 * </ul>
 * What the chain does, in one transaction (the caller's): the task's client link created or reused (an expired one is
 * replaced), the cuts put on it, A5 + {@code clientReview = AWAITING} + the delivery link in ONE CAS (R7), the history row,
 * the cuts' activity rows, and — for a whole parent — every output's internal decision reset so the client decides each
 * one. After commit: the client message READY_FOR_REVIEW (W5-D, {@code ClientMessageListener}: one per person per send,
 * to the invited contacts and the verified subscribers, §11) and the editor's in-app notice. The delivery link
 * ({@code Task.productLink}) becomes the review link unless a manager typed it (V69 — never over a manager's link; the
 * editor's own submission is replaced).
 *
 * <p><b>Order:</b> the advisory lock on the task's link, then the outputs' row locks (id order, {@link #lockLiveOutputs})
 * and every decision read under them, then the CAS, then the link rows. A lost CAS has therefore written nothing (T1
 * records its skip and commits); the slug is chosen under the lock before the CAS so the delivery link can be part of the
 * same UPDATE.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClientSendChain implements ClientSender {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    static final String CLIENT_REVIEW_AWAITING = "AWAITING";

    /** Where the review page's button may send from (V4): A2 / A4, and A7 (re-send after the client's fixes). */
    static final Set<String> READY_TO_SEND = Set.of(
            TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A7);

    /** §14 reason of T1's rows — machine-readable, kept from VX-E06 (tests and the FE read it). */
    static final String REASON_ADVANCE_PARENT = "advanceParentOnOutputsApproved";
    /** §14: the manual send of a parent whose other outputs were all approved — every output went (the T1 shape). */
    static final String REASON_WHOLE_PARENT = "sentWithEveryOutput";

    // §11 texts — fixed strings the tests read back.
    // English (owner 2026-10-04); 11-6's editor notice is TaskStatusNotices' — the same words as an admin's move into A5.
    static final String TITLE_SENT = xyz.hustlytasker.task.util.TaskStatusNotices.TITLE_SENT_TO_CLIENT;
    static final String TITLE_NEEDS_SENDER = "All videos are approved — someone who may send to the client needs to send it";
    static final String TITLE_READY_TO_SEND = "Task ready to send to the client";

    private final ReviewAssetRepository assetRepository;
    private final ReviewVersionRepository versionRepository;
    private final ReviewActivityRepository activityRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final ShareLinkItemRepository shareLinkItemRepository;
    private final TaskRepository taskRepository;
    private final TaskStatusRecorder taskStatusRecorder;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final ReviewSendPolicy reviewSendPolicy;
    private final AutomationSwitches automationSwitches;
    private final TaskManagerResolver taskManagerResolver;
    private final ReviewStaffNotifier staffNotifier;
    // §11 row 11-6 (W5-A): the editor's "sent to the client" notice, worded once for every way a task is sent.
    private final xyz.hustlytasker.task.util.TaskStatusNotices taskStatusNotices;
    private final ReviewProperties reviewProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final Clock clock;

    /**
     * One send.
     *
     * @param assetIds        the cuts that go on the link, in order
     * @param resetDecisions  a whole parent: every output's internal decision is cleared so the client decides each one
     * @param productLink     the delivery link the caller has for the task (kept unless empty or an old review link)
     * @param history         who / what / which switch — from, to and taskId are filled in here
     * @param notifyEditor    tell the task's editor (§11) — off when the caller already tells them (the status menu)
     */
    @Builder
    record Send(Task task, List<String> assetIds, boolean resetDecisions, String actorUserId, String productLink,
                boolean productLinkByManager, int expectedVersion, TaskStatusChange history, boolean notifyEditor) {
    }

    /** The send went through: the task as it is now, and the link the client holds. */
    record Sent(Task task, ShareLink link) {
    }

    /** What the send writes into the task's delivery link, and who that makes its writer (V69). */
    record Delivery(String link, ProductLinkSource source) {
    }

    // ================================================================================ the chain

    /**
     * §9.4 in the caller's transaction. Returns {@code null} when the CAS lost (the task changed since the caller read
     * it): nothing was written, the caller decides — a person gets an error, an automation records a skip (R7).
     */
    Sent send(Send s) {
        Task task = s.task();
        // One client link per task (the lookup is not race-safe alone). Re-entrant: the callers took it with the outputs.
        shareLinkRepository.acquireAdvisoryLock(SharesServiceImpl.LOCK_KEY_PREFIX + task.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        // Newest first. More than one live row is a broken invariant (an old link revived by hand before that was
        // refused): the newest is the one, the rest are revoked below — never a 500 on every later send.
        List<ShareLink> nonRevoked = shareLinkRepository.findByWorkspaceIdAndTaskIdAndNameAndRevokedAtIsNullOrderByCreatedAtDescIdDesc(
                task.getWorkspaceId(), task.getId(), SharesServiceImpl.PRIMARY_SHARE_NAME);
        ShareLink found = nonRevoked.isEmpty() ? null : nonRevoked.get(0);
        // AC9 "link khách mở được": an expired link would mail the client a dead door — it is replaced, not reused.
        ShareLink live = found != null && !SharesServiceImpl.expired(found, now) ? found : null;
        String slug = live != null ? live.getSlug() : UUID.randomUUID().toString();
        Delivery delivery = deliveryLink(task.getId(), s.productLink(), s.productLinkByManager(), slug);

        int updated = taskRepository.casSendToClient(task.getId(), TaskStatusCatalog.REVIEW_A5, CLIENT_REVIEW_AWAITING,
                delivery.link(), delivery.source(), s.expectedVersion());
        if (updated == 0) {
            return null;
        }
        taskStatusRecorder.changed(s.history().toBuilder()
                .taskId(task.getId()).from(task.getStatus()).to(TaskStatusCatalog.REVIEW_A5).build());

        for (ShareLink other : nonRevoked) {
            if (live == null || !other.getId().equals(live.getId())) {
                shareLinkRepository.setRevoked(other.getId(), now, now);
            }
        }
        ShareLink link = live;
        if (link == null) {
            link = shareLinkRepository.saveAndFlush(ShareLink.builder()
                    .slug(slug)
                    .workspaceId(task.getWorkspaceId())
                    .taskId(task.getId())
                    .name(SharesServiceImpl.PRIMARY_SHARE_NAME)
                    .createdById(s.actorUserId())
                    .build());
        }
        for (String assetId : s.assetIds()) {
            shareLinkItemRepository.insertIfAbsentForAsset(UUID.randomUUID().toString(), link.getId(), assetId);
        }
        if (s.resetDecisions()) {
            // The team's approvals were for the internal round; the client decides each output afresh (T1, AC28).
            for (String assetId : s.assetIds()) {
                assetRepository.setStatus(assetId, null);
            }
        }
        for (String assetId : s.assetIds()) {
            // saveAndFlush: the bulk updates around it clear the persistence context (RV-20 / F17-1).
            activityRepository.saveAndFlush(ReviewActivity.builder()
                    .type(ReviewActivityTypes.TASK_SENT_TO_CLIENT)
                    .workspaceId(task.getWorkspaceId())
                    .taskId(task.getId())
                    .assetId(assetId)
                    .actorUserId(s.actorUserId())
                    .createdAt(now)
                    .build());
        }
        Task sent = taskRepository.findById(task.getId()).orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // W5-A: what the client now sees — the head of each sent cut, read under the send's locks, in the link's order.
        Map<String, String> heads = assetRepository.findAllById(s.assetIds()).stream()
                .filter(a -> a.getCurrentVersionId() != null)
                .collect(Collectors.toMap(ReviewAsset::getId, ReviewAsset::getCurrentVersionId, (a, b) -> a));
        List<String> versionIds = s.assetIds().stream().map(heads::get).filter(java.util.Objects::nonNull).toList();

        // Last (F17-1): the after-commit work goes through the event registry, a JPA insert.
        if (s.notifyEditor()) {
            // 11-6: the editor, once per send (never the editor who sent it — 11-G1).
            taskStatusNotices.send(taskStatusNotices.sentToClient(sent, s.actorUserId(), s.assetIds().size(), null));
        }
        eventPublisher.publishEvent(new TaskSentToClientEvent(task.getWorkspaceId(), task.getId(),
                List.copyOf(s.assetIds()), link.getSlug(), s.actorUserId(), versionIds,
                s.history() == null ? null : s.history().trigger(),
                s.history() == null ? null : s.history().switchCode(),
                // W5-D: names this send — the client's READY_FOR_REVIEW goes once per person per send (ClientMessageListener).
                sent.getVersion()));
        AUDIT_LOG.info("event=REVIEW_TASK_SENT_TO_CLIENT userId={} taskId={} workspaceId={} assets={} from={} shareId={}",
                s.actorUserId(), task.getId(), task.getWorkspaceId(), s.assetIds().size(), task.getStatus(), link.getId());
        return new Sent(sent, link);
    }

    // ================================================================================ V4: the review page's button

    /**
     * V4 — "Approve &amp; send" on {@code asset}. The caller has checked the permission (R6 / Extended editor permissions)
     * and the status (A2/A4/A7). A PARENT whose OTHER live outputs are all approved goes whole, like T1 — pressing the
     * button on the last output is that output's approval — whether or not T1 is on; otherwise only the cut on screen
     * goes, as before (Q1-B: the task follows that cut).
     *
     * <p>Everything is read under the send's locks ({@link #lockLiveOutputs}): the head that goes is the head now, and a
     * READY of one of these cuts either finished first or runs (and revokes) after this send committed.
     *
     * @param expectedVersionId the version the reviewer had on screen (null: not given — older clients); a different head
     *                          now is a cut nobody reviewed, refused with {@code REVIEW_SEND_HEAD_CHANGED}
     * @throws AppException {@code REVIEW_TASK_ALREADY_SENT} when another send won the race (AC19), else
     *                      {@code TASK_VERSION_CONFLICT}
     */
    Sent approveAndSend(String callerUserId, ReviewAsset asset, Task task, String expectedVersionId) {
        List<ReviewAsset> outputs = lockLiveOutputs(task);
        ReviewAsset onScreen = outputs.stream().filter(o -> o.getId().equals(asset.getId())).findFirst()
                // Binned (or moved off the task) while the reviewer looked at it: the same answer as a missing asset.
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        if (expectedVersionId != null && !expectedVersionId.equals(onScreen.getCurrentVersionId())) {
            throw new AppException(ErrorCode.REVIEW_SEND_HEAD_CHANGED);
        }
        boolean wholeParent = task.getKind() == TaskKind.PARENT && outputs.stream()
                .filter(o -> !o.getId().equals(asset.getId()))
                .allMatch(ClientSendChain::approved);
        List<String> assetIds = wholeParent ? onScreenFirst(asset.getId(), outputs) : List.of(asset.getId());
        TaskStatusChange.TaskStatusChangeBuilder history = TaskStatusChange.builder()
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON)
                .actorType(TaskStatusHistory.ActorType.USER)
                .actorUserId(callerUserId)
                .source(TaskStatusHistory.Source.INTERNAL)
                .assetId(asset.getId());
        if (wholeParent && assetIds.size() > 1) {
            history.reason(REASON_WHOLE_PARENT);
        }
        Sent sent = send(Send.builder()
                .task(task)
                .assetIds(assetIds)
                .resetDecisions(wholeParent)
                .actorUserId(callerUserId)
                .productLink(task.getProductLink())
                .productLinkByManager(task.getProductLinkSource() == ProductLinkSource.MANAGER)
                .expectedVersion(task.getVersion())
                .history(history.build())
                .notifyEditor(true)
                .build());
        if (sent == null) {
            // AC19: the other manager's send won. Re-read (the CAS cleared the persistence context): already with the
            // client is the clear answer; anything else is the generic "changed meanwhile, reload".
            Task now = taskRepository.findById(task.getId()).orElse(null);
            throw new AppException(now != null && TaskStatusCatalog.REVIEW_A5.equals(now.getStatus())
                    ? ErrorCode.REVIEW_TASK_ALREADY_SENT : ErrorCode.TASK_VERSION_CONFLICT);
        }
        return sent;
    }

    // ================================================================================ port: an admin's move into A5

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Task sendOnStatusMove(String callerUserId, Task task, int expectedVersion, String productLink,
                                 boolean productLinkByManager, TaskStatusChange history) {
        List<ReviewAsset> outputs = lockLiveOutputs(task);
        // R5 / principle 3: only cuts that finished processing go to the client — none, nothing to send, no A5.
        List<ReviewAsset> ready = withReadyHead(task.getWorkspaceId(), outputs);
        if (ready.isEmpty()) {
            throw new AppException(ErrorCode.TASK_CLIENT_REVIEW_NOTHING_TO_SEND);
        }
        // A parent whose outputs are all approved goes in the T1 shape: the client decides each output afresh.
        boolean wholeParent = task.getKind() == TaskKind.PARENT && outputs.stream().allMatch(ClientSendChain::approved);
        Sent sent = send(Send.builder()
                .task(task)
                .assetIds(ready.stream().map(ReviewAsset::getId).toList())
                .resetDecisions(wholeParent)
                .actorUserId(callerUserId)
                .productLink(productLink)
                .productLinkByManager(productLinkByManager)
                .expectedVersion(expectedVersion)
                .history(history)
                // The status menu already tells the editor what the admin did (with the admin's note).
                .notifyEditor(false)
                .build());
        if (sent == null) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        return sent.task();
    }

    // ================================================================================ T1 (V4a)

    /**
     * T1 — the last still-unapproved live output of a parent was approved; if every live output is now approved and the
     * approver may send (R11: admins, and the task's editor under Extended editor permissions), the same chain sends the
     * whole parent. Runs in a transaction of its OWN, after the approval committed, and never throws: the approval is
     * the reviewer's action, the advance is an automation that must not undo it (principle 6, R7, §15). A lost CAS is a
     * {@code LOST_OPTIMISTIC_LOCK} skip row, any other failure an {@code OTHER} one; both answer {@link ParentAdvance#SKIPPED}.
     */
    public ParentAdvance advanceParent(String callerUserId, String assetId) {
        TaskStatusChange[] attempted = new TaskStatusChange[1];
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            ParentAdvance result = tx.execute(status -> advanceParentInTx(callerUserId, assetId, attempted));
            return result == null ? ParentAdvance.NOT_APPLICABLE : result;
        } catch (RuntimeException e) {
            log.error("T1: advancing the parent of assetId={} failed — the approval stands", assetId, e);
            if (attempted[0] != null) {
                // Outside the rolled-back transaction: the history still says T1 looked and why it did not act (§14).
                taskStatusRecorder.skipped(attempted[0].toBuilder()
                        .reason(REASON_ADVANCE_PARENT + ": " + e.getClass().getSimpleName()).build(), SkipReason.OTHER);
            }
            return ParentAdvance.SKIPPED;
        }
    }

    private ParentAdvance advanceParentInTx(String callerUserId, String assetId, TaskStatusChange[] attempted) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null || !automationSwitches.t1(asset.getWorkspaceId())) {
            // T1 off (default, Q1-B): the task follows whichever cut is approved and sent first.
            return ParentAdvance.NOT_APPLICABLE;
        }
        String workspaceId = asset.getWorkspaceId();
        // T1.1-race: two approvals of the last two outputs finishing together — the second waits here and then reads the
        // first one's outcome (each reads the outputs only after its own approval committed, so one of them sees all).
        shareLinkRepository.acquireAdvisoryLock(SharesServiceImpl.LOCK_KEY_PREFIX + asset.getTaskId());
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), workspaceId).orElse(null);
        if (task == null || task.getKind() != TaskKind.PARENT || Boolean.TRUE.equals(task.getIsArchived())
                || !READY_TO_SEND.contains(task.getStatus())) {
            return ParentAdvance.NOT_APPLICABLE;
        }
        List<ReviewAsset> outputs = lockLiveOutputs(task);
        if (outputs.isEmpty() || !outputs.stream().allMatch(ClientSendChain::approved)) {
            return ParentAdvance.OUTPUTS_PENDING;
        }
        // §14 / AC53: T1 moves the task as the system, set off by this approval; the approver stays on the row.
        TaskStatusChange.TaskStatusChangeBuilder t1 = TaskStatusChange.builder()
                .taskId(task.getId())
                .from(task.getStatus())
                .to(TaskStatusCatalog.REVIEW_A5)
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON)
                .switchCode(TaskStatusHistory.SwitchCode.T1)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                .actorUserId(callerUserId)
                .source(TaskStatusHistory.Source.INTERNAL)
                .reason(REASON_ADVANCE_PARENT)
                .assetId(assetId);
        attempted[0] = t1.build();

        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(m -> TaskAccessGuard.isAdmin(m.getRole())).orElse(false);
        if (!reviewSendPolicy.maySendToClient(callerUserId, admin, task)) {
            // R11: the last approver may not send — T1 does not do it for them. One skip row and one round of notices per
            // approver and set of cuts (R8: approving the same cuts again repeats nothing).
            boolean first = taskStatusRecorder.skipped(t1.eventKey(needsSenderKey(callerUserId, outputs)).build(),
                    SkipReason.NOT_PERMITTED);
            if (first) {
                staffNotifier.send(needsSenderNotices(task, callerUserId));
            }
            return ParentAdvance.NEEDS_SENDER;
        }

        Sent sent = send(Send.builder()
                .task(task)
                .assetIds(onScreenFirst(assetId, outputs))
                .resetDecisions(true)
                .actorUserId(callerUserId)
                .productLink(task.getProductLink())
                .productLinkByManager(task.getProductLinkSource() == ProductLinkSource.MANAGER)
                .expectedVersion(task.getVersion())
                .history(attempted[0])
                .notifyEditor(true)
                .build());
        if (sent == null) {
            // R7: someone changed the task between our read and write — skipped quietly, on the record; nothing was written.
            taskStatusRecorder.skipped(attempted[0], SkipReason.LOST_OPTIMISTIC_LOCK);
            return ParentAdvance.SKIPPED;
        }
        AUDIT_LOG.info("event=REVIEW_PARENT_ADVANCED userId={} taskId={} workspaceId={} outputs={}",
                callerUserId, task.getId(), workspaceId, outputs.size());
        return ParentAdvance.SENT;
    }

    // ================================================================================ helpers

    /**
     * Every live output (asset) of the task, oldest first — the order they go on the link — read under the send's locks
     * (§9.4 / R5, W3 fix): the task's advisory lock first (every send and T1 take it first), then each output's row lock
     * in id order, each row read again under its lock. The READY of a cut holds that same row lock while it moves the
     * head and revokes the links holding it (V7), so it either committed before (this send sees, and sends, the head it
     * made — or refuses it as not the one reviewed) or waits until this send committed (and then revokes the link this
     * send made). Before, a READY landing mid-send revoked nothing (the new link was not visible yet), and its listener
     * read the task still at A2: A5 with a live link serving a head nobody reviewed.
     */
    private List<ReviewAsset> lockLiveOutputs(Task task) {
        shareLinkRepository.acquireAdvisoryLock(SharesServiceImpl.LOCK_KEY_PREFIX + task.getId());
        List<ReviewAsset> candidates = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(
                        List.of(task.getWorkspaceId()), List.of(task.getId())).stream()
                .sorted(Comparator.comparing(ReviewAsset::getId))
                .toList();
        List<ReviewAsset> locked = new ArrayList<>(candidates.size());
        for (ReviewAsset output : candidates) {
            // refresh, not findAndLockById: the latter hands back the instance already in the persistence context, with
            // the head it had when it was first read (ReviewExplorerServiceImpl.lockLiveAsset, same lesson).
            entityManager.refresh(output, LockModeType.PESSIMISTIC_WRITE);
            if (output.getDeletedAt() == null && task.getId().equals(output.getTaskId())) {
                locked.add(output);
            }
        }
        return locked.stream()
                .sorted(Comparator.comparing(ReviewAsset::getCreatedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(ReviewAsset::getId))
                .toList();
    }

    /** The outputs whose head version finished processing and is not binned. */
    private List<ReviewAsset> withReadyHead(String workspaceId, List<ReviewAsset> outputs) {
        List<String> heads = outputs.stream().map(ReviewAsset::getCurrentVersionId).filter(id -> id != null).toList();
        if (heads.isEmpty()) {
            return List.of();
        }
        Map<String, ReviewVersion> byId = versionRepository.findByWorkspaceIdAndIdIn(workspaceId, heads).stream()
                .collect(Collectors.toMap(ReviewVersion::getId, Function.identity()));
        return outputs.stream().filter(o -> {
            ReviewVersion head = o.getCurrentVersionId() == null ? null : byId.get(o.getCurrentVersionId());
            return head != null && head.getDeletedAt() == null && head.getPipelineStatus() == ReviewPipelineStatus.READY;
        }).toList();
    }

    /** The team's internal approval of an output (its card says "Hoàn tất"). */
    private static boolean approved(ReviewAsset output) {
        return TaskStatusCatalog.COMPLETED.equals(output.getStatusId());
    }

    private static List<String> onScreenFirst(String assetId, List<ReviewAsset> outputs) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(assetId);
        outputs.forEach(o -> ids.add(o.getId()));
        return List.copyOf(ids);
    }

    /**
     * §9.4: the task's delivery link becomes the review link unless a MANAGER typed it (a Drive folder, a Frame.io page —
     * never overwritten). The editor's own "submit by link" (guided Submit, the In progress → Revision delivery) shares
     * the column but is their internal submission: before V69 nothing told the two apart, so the client's "View delivery"
     * opened the editor's raw link instead of the cut that was sent. Empty, an old review link of this task, or a link of
     * unknown writer (rows from before V69 — every send then replaced it) all become the review link.
     */
    Delivery deliveryLink(String taskId, String current, boolean typedByManager, String slug) {
        String reviewUrl = reviewProperties.getClientPortalBaseUrl() + "/r/" + slug;
        if (!typedByManager || current == null || current.isBlank() || isOldReviewLink(taskId, current.trim())) {
            return new Delivery(reviewUrl, ProductLinkSource.REVIEW_LINK);
        }
        return new Delivery(current, ProductLinkSource.MANAGER);
    }

    /**
     * A {@code /r/<slug>} link whose slug is one of this task's links (live or revoked — any base URL, the portal may
     * have moved), or a link to this portal's {@code /r/} whose slug no longer resolves. Another task's review link is
     * not "old": somebody put it there on purpose.
     */
    private boolean isOldReviewLink(String taskId, String link) {
        int at = link.lastIndexOf("/r/");
        if (at < 0) {
            return false;
        }
        String slug = link.substring(at + 3);
        for (char stop : new char[]{'?', '#', '/'}) {
            int cut = slug.indexOf(stop);
            if (cut >= 0) {
                slug = slug.substring(0, cut);
            }
        }
        if (slug.isBlank()) {
            return false;
        }
        var share = shareLinkRepository.findBySlug(slug);
        if (share.isPresent()) {
            return taskId.equals(share.get().getTaskId());
        }
        return link.startsWith(reviewProperties.getClientPortalBaseUrl() + "/r/");
    }

    /** R8 for T1's NEEDS_SENDER: the same approver, the same cuts — one row, one round of notices. */
    private static String needsSenderKey(String callerUserId, List<ReviewAsset> outputs) {
        String cuts = outputs.stream().map(o -> o.getId() + "@" + o.getCurrentVersionId()).sorted()
                .collect(Collectors.joining(","));
        return "needsSender:" + callerUserId + ":"
                + UUID.nameUUIDFromBytes(cuts.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * §11 row "T1 mà người duyệt cuối không có quyền gửi" (11-7): the approver hears what is missing — a notice FROM the
     * system TO the person whose approval could not complete the send, so it names no actor (11-G1 would drop it) — and the
     * task's managers that the parent is ready (in-app, never twice: R8 above).
     */
    private List<ReviewStaffNotifier.Notice> needsSenderNotices(Task task, String approverId) {
        List<ReviewStaffNotifier.Notice> notices = new ArrayList<>();
        notices.add(ReviewStaffNotifier.Notice.builder()
                .userId(approverId)
                .type(NotificationType.TASK_STATUS_CHANGED)
                .title(TITLE_NEEDS_SENDER)
                .body("Every video of " + StaffNoticeText.quoted(task.getTitle()) + " is approved internally. Someone who "
                        + "may send to the client needs to press Approve & send.")
                .taskId(task.getId())
                .actorId(null)
                .build());
        for (String managerId : ReviewStaffNotifier.without(taskManagerResolver.managersOf(task), approverId)) {
            notices.add(ReviewStaffNotifier.Notice.builder()
                    .userId(managerId)
                    .type(NotificationType.TASK_STATUS_CHANGED)
                    .title(TITLE_READY_TO_SEND)
                    .body("Every video of " + StaffNoticeText.quoted(task.getTitle()) + " is approved internally. Press "
                            + "Approve & send to send it to the client.")
                    .taskId(task.getId())
                    .actorId(approverId)
                    .build());
        }
        return notices;
    }
}
