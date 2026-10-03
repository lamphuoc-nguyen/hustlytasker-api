package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.auth.service.EmailService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.TaskStatusFlipResponse;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.event.ReviewFixConfirmedEvent;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.GuestSessionRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.util.ClientLinkRevoker;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.AutomationSwitches;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * F07 C2 ({@code approve-send}, #14-33) + C3 ({@code confirm-fix}, #34-43) — "TaskSyncService" (TS)
 * của sequence diagram.
 *
 * <p><b>Guard admin/assignee dùng LẠI nguyên {@link TaskTransitionGuard#ensureCallerAllowed}</b>, đã
 * có từ F04, thay vì viết guard mới — checklist §0 chốt đúng việc đó cho phần "admin". Đối chiếu
 * lại DOM 2 alt-block bằng toạ độ y (không đọc theo thứ tự xuất hiện trong HTML, đúng phương pháp
 * checklist §Nguồn đối chiếu yêu cầu) cho kết quả LỆCH với bản tóm tắt ban đầu của checklist:
 * <ul>
 *   <li><b>C2 (msg#21, y=1342, "Chỉ người quản lý mới duyệt gửi khách")</b>: {@code REVIEW_A5} nằm
 *       trong {@code TaskStatusCatalog.CLIENT_FACING}, nên {@code ensureCallerAllowed} tự động chặn
 *       MỌI non-admin (kể cả chính assignee) — đúng "admin-only" của message #21, không cần logic
 *       thêm.</li>
 *   <li><b>C3 (msg#37, y=2410)</b>: loopText thật sự gần message này (y=2378) là
 *       {@code "[Không phải admin và không phải assignee]"} — KHÔNG PHẢI {@code "[updateTaskStatus
 *       trả về error]"} như bản tóm tắt đầu tiên gán nhầm cho cụm 3 (bản đó thuộc cụm 2, gần msg#24-26
 *       hơn, y=1623). Nghĩa là C3 cho phép ADMIN <b>HOẶC</b> assignee xác nhận đã sửa, không phải chỉ
 *       assignee. {@code REVIEW_A4}/{@code REVIEW_A7} không nằm trong {@code CLIENT_FACING}/
 *       {@code TERMINAL} nên {@code ensureCallerAllowed} đã tự cho phép đúng combo này — không cần
 *       nhánh if riêng.</li>
 * </ul>
 *
 * <p><b>RV (2026-09-10)</b> thêm ba method của cạnh "F7 Mux READY" (RV-1, Giai đoạn B), {@code markFeedbackDone} và
 * {@code confirmTaskComplete} (Giai đoạn C), và sửa hai lỗi thật của hai hành động cũ: resolve theo cả asset (RV-5) và
 * dòng activity {@code TASK_SENT_TO_CLIENT} bị {@code clear()} nuốt (RV-20). Mọi hành vi khác giữ đúng Java trước RV —
 * hệ Next.js cũ chỉ là tham khảo luồng (chủ dự án chốt 2026-09-10).
 *
 * <p><b>Status automation v2 (2026-10-03, W1)</b>: a ready cut moves the task again (V1/E1/E1b under C1 — VX-E08 is
 * superseded), V7 revokes the client link whenever the client holds one (APPROVED included), the client's decisions
 * follow V5/V8 under C2, every change and every skip goes through {@link TaskStatusRecorder}, and every notice goes out
 * after commit through {@link ReviewStaffNotifier} to "the manager" of {@link TaskManagerResolver}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskSyncServiceImpl implements TaskSyncService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private static final String CLIENT_REVIEW_AWAITING = "AWAITING";
    /** F08 msg#51/#54. Cột {@code Task.clientReview} là text tự do — xem §6 rủi ro 5 của checklist F08. */
    private static final String CLIENT_REVIEW_CHANGES = "CHANGES";
    private static final String CLIENT_REVIEW_APPROVED = "APPROVED";

    /**
     * Spec v2 §9.3 / AC11 — statuses where a client's "Request changes" does NOT move the task: A6/A7 never go back
     * ("không đổi, không lùi"), Revision is already the fallback target, and the queue has no editor to fix anything (R4).
     * Every other open status that is not A5 falls back to Revision (AC12) — this replaces F08's narrow
     * {@code Đang thực hiện}-only reading (2026-08-26), which v2 supersedes.
     */
    private static final Set<String> GUEST_CHANGES_NO_MOVE = Set.of(
            TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7, TaskStatusCatalog.REVISION,
            TaskStatusCatalog.WAITING_FOR_ASSIGN);

    /** C2 msg#22 + state machine §4: A2/A4 → A5, và A7 → A5 (re-send sau khi sửa feedback khách). */
    private static final Set<String> READY_TO_SEND = Set.of(
            TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A7);

    /** C3 state machine §4: A3 → A4 (nội bộ), A6 → A7 (khách). */
    private static final Map<String, String> FIX_TARGET = Map.of(
            TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A4,
            TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7);

    /** RV C1 — state F07: A2 → A3 ("F8 markFeedbackDone") và A4 → A3 ("F8 mở vòng feedback mới"). */
    private static final Set<String> FEEDBACK_OPEN_FROM = Set.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4);

    /** RV C2 — {@code Q-RV-9}: state F07 vẽ đúng hai cạnh vào Hoàn tất từ vòng review — A2 ("đường nội bộ") và A5. */
    private static final Set<String> COMPLETE_FROM = Set.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A5);

    /**
     * V7 (decision 2026-10-03) — the link "has been sent": the client is waiting ({@code AWAITING}), asked for changes
     * ({@code CHANGES}) or already approved ({@code APPROVED}) — an approved cut is still on a live link that would now
     * show the new, unapproved head. Null is "never sent". One definition, shared with the revoke itself.
     */
    private static final Set<String> SENT_CLIENT_REVIEW = ClientLinkRevoker.SENT_CLIENT_REVIEW;

    /** §9.1 step 5, V1 (C1): the statuses a ready cut moves to A2. A5 only when it has no live client link (else V7). */
    private static final Set<String> V1_FROM = Set.of(TaskStatusCatalog.IN_PROGRESS, TaskStatusCatalog.REVISION,
            TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A5);

    /** §9.2 E1 (C1): a cut ready while the editor never pressed Start — the task goes to Quá hạn. */
    private static final Set<String> E1_FROM = Set.of(TaskStatusCatalog.ASSIGNED, TaskStatusCatalog.ASSIGNED_LEGACY);

    /** Số lần đọc-lại-rồi-CAS khi cú lật do sự kiện thua một update đồng thời (vd một lượt sửa tiêu đề cùng lúc). */
    private static final int EVENT_FLIP_ATTEMPTS = 3;

    /** §14 "lý do" of the READY rows, machine-readable like VX-E06's (V67 backfills the V7 one by this exact text). */
    static final String REASON_V1 = "moveToReviewWhenReady";
    static final String REASON_E1 = "readyBeforeStart";
    static final String REASON_E1B = "readyWhileOverdue";
    static final String REASON_V7 = "revokeClientExposureOnNewVersion";
    static final String REASON_TRASHED = "readyWhileTrashed";
    /** §9.2: a head moved by an admin's restore or stack is not the editor's submission — only V7 runs. */
    static final String REASON_HEAD_CHANGED = "headChangedByRestoreOrStack";
    /** §9.3 "Chỉ chấp nhận khi": the client's request on a task nobody put in front of them moves nothing. */
    static final String REASON_NOT_SENT = "notSentToClient";
    /** §9.5 / §14: the client approved — recorded, the task stays for an admin to confirm Hoàn tất (V9). */
    static final String REASON_V8 = "Client approved on the review link — stays until an admin confirms Hoàn tất (V8)";

    // §11 texts. Fixed strings, not templates the tests have to rebuild.
    static final String TITLE_V1 = "Task chuyển → " + TaskStatusCatalog.REVIEW_A2;
    static final String TITLE_E1 = "Nộp bài khi chưa bấm Bắt đầu — task chuyển " + TaskStatusCatalog.OVERDUE;
    static final String TITLE_E1B = "Nộp bài khi task đã " + TaskStatusCatalog.OVERDUE;
    static final String TITLE_LINK_REVOKED = "Link khách đã bị thu hồi do có bản mới";
    /** V7 moved the task out of the client round but no live link was left to revoke (revoked by hand before). */
    static final String TITLE_V7_MOVED = "Bản mới trong vòng khách duyệt — task chuyển → ";
    static final String TITLE_FIX_CONFIRMED = "Editor đã xác nhận sửa xong feedback";

    private final ReviewAssetRepository assetRepository;
    private final ReviewActivityRepository activityRepository;
    // R5 / V7: the one rule for which client links a new head revokes (also run, earlier, by whoever moved the head).
    private final ClientLinkRevoker clientLinkRevoker;
    private final ReviewCommentRepository commentRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskRepository taskRepository;
    // Spec v2 §14: every row of task status history — changes and skips — goes through the one recorder.
    private final TaskStatusRecorder taskStatusRecorder;
    // §14 "Ai" + "bản liên quan": the client's self-declared identity and the version number, snapshotted into the row.
    private final GuestSessionRepository guestSessionRepository;
    private final ReviewVersionRepository reviewVersionRepository;
    private final TaskTransitionGuard taskTransitionGuard;
    private final ReviewSendPolicy reviewSendPolicy;
    private final ReviewAccessGuard reviewAccessGuard;
    // F17 F: cả hai caller của loadAssetTaskContext đều là đường ghi (duyệt & gửi khách — tạo ShareLink qua
    // SharesService; xác nhận sửa xong) — bảng rule × path hàng "share/decision". Guard ở đây, không ở
    // SharesService: getOrCreatePrimaryShareForAsset chạy REQUIRES_NEW trong listener AFTER_COMMIT, ném ở đó bị nuốt.
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final TaskAdminNotifier taskAdminNotifier;
    private final SharesService sharesService;
    private final GuestSubscriptionService guestSubscriptionService;
    private final NotificationRepository notificationRepository;
    private final NotificationEmailGate notificationEmailGate;
    private final EmailService emailService;
    private final ReviewProperties reviewProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final xyz.hustlytasker.tenant.service.WorkspaceSettingsService workspaceSettingsService;
    private final AgencyNotificationDefaults agencyNotificationDefaults;
    // Spec v2: the switches (C1, C2, T3...), "the manager" (§3), the after-commit notices (§15) and the R8 replay check.
    private final AutomationSwitches automationSwitches;
    private final TaskManagerResolver taskManagerResolver;
    private final ReviewStaffNotifier staffNotifier;
    private final TaskStatusHistoryRepository taskStatusHistoryRepository;
    // "Editor X đã nộp bản vN…" (§9.2) — the uploader's name.
    private final UserRepository userRepository;
    private final Clock clock;

    private record AssetTaskContext(ReviewAsset asset, Task task, WorkspaceRole callerRole) {
    }

    /** §14 "Video, bản liên quan" — the version an event (READY, a client's decision) is about. */
    private record VersionRef(String versionId, Integer versionNumber) {
        static final VersionRef NONE = new VersionRef(null, null);
    }

    /** The version's number for a history row; an id that no longer resolves keeps its id (history outlives files). */
    private VersionRef versionRef(String versionId) {
        return versionId == null ? VersionRef.NONE : reviewVersionRepository.findById(versionId)
                .map(v -> new VersionRef(v.getId(), v.getVersionNumber()))
                .orElse(new VersionRef(versionId, null));
    }

    // ================================================================================ C2

    @Override
    @Transactional
    public TaskStatusFlipResponse approveAndSendToClient(String callerUserId, String assetId) {
        AssetTaskContext ctx = loadAssetTaskContext(callerUserId, assetId);
        Task task = ctx.task();

        // msg#21 trước msg#22 (y=1342 < y=1431) — guard quyền trước, guard trạng thái sau. Velox: the workspace may let
        // the assigned editor send their own cut (ReviewSendPolicy); anyone else still goes through the F04 guard.
        if (!reviewSendPolicy.maySendToClient(callerUserId, TaskAccessGuard.isAdmin(ctx.callerRole()), task)) {
            taskTransitionGuard.ensureCallerAllowed(callerUserId, ctx.callerRole(), task, TaskStatusCatalog.REVIEW_A5);
        }

        if (!READY_TO_SEND.contains(task.getStatus())) {
            throw new AppException(ErrorCode.REVIEW_TASK_NOT_READY_TO_SEND);
        }

        Task updated = flipStatus(task, TaskStatusCatalog.REVIEW_A5, staffButton(callerUserId, assetId));

        AUDIT_LOG.info("event=REVIEW_TASK_SENT_TO_CLIENT userId={} taskId={} workspaceId={} assetId={}",
                callerUserId, task.getId(), task.getWorkspaceId(), assetId);

        // #27-32: mọi phần còn lại (activity log, ShareLink, clientReview/productLink, notify khách)
        // là bridge best-effort — flip A5 ở trên ĐÃ COMMIT khi listener này chạy, một lỗi ở đây không
        // được rollback nó (#32). Xem javadoc TaskSentToClientEvent.
        eventPublisher.publishEvent(new TaskSentToClientEvent(
                task.getWorkspaceId(), task.getId(), assetId, callerUserId));

        return toFlipResponse(updated);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTaskSentToClient(TaskSentToClientEvent event) {
        try {
            // #27 — saveAndFlush, KHÔNG save (RV-20): hai bước dưới là casUpdateClientReview, một
            // @Modifying(clearAutomatically) không flush. Với save() dòng activity còn nằm trong action queue lúc
            // clear() chạy và bị vứt đi im lặng — đúng bẫy F17-1, và không test nào từng đếm dòng này.
            activityRepository.saveAndFlush(ReviewActivity.builder()
                    .type(ReviewActivityTypes.TASK_SENT_TO_CLIENT)
                    .workspaceId(event.workspaceId())
                    .taskId(event.taskId())
                    .assetId(event.assetId())
                    .actorUserId(event.actorUserId())
                    .createdAt(LocalDateTime.now(clock))
                    .build());

            // #28-29
            var share = sharesService.getOrCreatePrimaryShareForAsset(
                    event.workspaceId(), event.taskId(), event.assetId(), event.actorUserId());

            // #30
            String productLink = reviewProperties.getClientPortalBaseUrl() + "/r/" + share.getSlug();
            Task freshTask = taskRepository.findById(event.taskId()).orElse(null);
            if (freshTask != null) {
                int updated = taskRepository.casUpdateClientReview(
                        event.taskId(), CLIENT_REVIEW_AWAITING, productLink, freshTask.getVersion());
                if (updated == 0) {
                    log.warn("F07 C2 bridge: casUpdateClientReview thua race cho taskId={} — bỏ qua, flip A5 vẫn giữ nguyên",
                            event.taskId());
                }
            }

            // #31 — stub TODO(F08) của F07 đã được thay thật, 2026-08-26 (F08 D4).
            //
            // Người nhận KHÔNG phải "khách của link này": đó là tập A11 — chỉ những địa chỉ đã tự nhập
            // mã PIN để xác minh và chưa huỷ đăng ký. Một khách từng gõ tên+email để bình luận
            // (GuestSession) KHÔNG có mặt ở đây, và đó là điểm khác biệt cốt lõi so với cách đọc
            // "gửi cho mọi khách đã ghé link". Xem GuestSubscriptionRepository.findActiveRecipients.
            //
            // Không có người nhận nào là trạng thái BÌNH THƯỜNG (asset mới, chưa ai xác minh) —
            // notifyGuestsOfAsset tự xử lý im lặng, không ném và không cảnh báo.
            guestSubscriptionService.notifyGuestsOfAsset(event.assetId(), share.getSlug());
        } catch (Exception e) {
            // #32: log rồi bỏ qua, KHÔNG rethrow — flip A5 đã commit ở transaction khác, không có gì
            // để rollback từ đây nữa.
            AUDIT_LOG.info("event=REVIEW_TASK_SYNC_BRIDGE_FAILED taskId={} workspaceId={}",
                    event.taskId(), event.workspaceId());
            log.error("F07 C2: bridge lỗi (DB/share/email) cho taskId={}", event.taskId(), e);
        }
    }

    // ================================================================================ C3

    @Override
    @Transactional
    public TaskStatusFlipResponse confirmFixDone(String callerUserId, String assetId) {
        AssetTaskContext ctx = loadAssetTaskContext(callerUserId, assetId);
        Task task = ctx.task();

        // msg#37 trước msg#38 (y=2410 < y=2499). REVIEW_A4 chỉ dùng làm đại diện gọi guard — kết quả
        // giống hệt REVIEW_A7 vì cả 2 đều không nằm trong CLIENT_FACING/TERMINAL (xem javadoc class).
        taskTransitionGuard.ensureCallerAllowed(callerUserId, ctx.callerRole(), task, TaskStatusCatalog.REVIEW_A4);

        String targetStatus = FIX_TARGET.get(task.getStatus());
        if (targetStatus == null) {
            throw new AppException(ErrorCode.REVIEW_TASK_NOT_IN_FEEDBACK);
        }

        Task updated = flipStatus(task, targetStatus, staffButton(callerUserId, assetId));

        AUDIT_LOG.info("event=REVIEW_TASK_FIX_CONFIRMED userId={} taskId={} workspaceId={} assetId={} toStatus={}",
                callerUserId, task.getId(), task.getWorkspaceId(), assetId, targetStatus);

        eventPublisher.publishEvent(new ReviewFixConfirmedEvent(
                task.getWorkspaceId(), task.getId(), assetId, callerUserId));

        return toFlipResponse(updated);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onReviewFixConfirmed(ReviewFixConfirmedEvent event) {
        try {
            // #41 + RV-5: đóng vòng feedback trên MỌI version của asset. Trước RV câu này chỉ resolve head lúc bấm —
            // nhưng editor thường up bản sửa (head đổi) rồi mới bấm "Đã sửa xong", nên feedback của vòng trước bị
            // bỏ lại mở.
            commentRepository.resolveAllOpenRootCommentsOfAsset(
                    event.assetId(), LocalDateTime.now(clock), event.actorUserId());
            if (!event.notifyManagers()) {
                // V7 + T3 (a revised cut while the client held the link): the managers get ONE notice — the revoke one,
                // which already says the task moved on to A7 (§11: one notice per person per event).
                return;
            }
            // #42 + spec v2 §3/§11: "the manager" (assigner, else every OWNER/ADMIN), in-app + email, never the actor.
            // The staff notifier writes after THIS listener's transaction commits, each row on its own.
            Task task = taskRepository.findById(event.taskId()).orElse(null);
            if (task == null) {
                return;
            }
            String body = "Task: " + task.getTitle() + " vừa được cập nhật sau khi sửa feedback, cần xem lại.";
            staffNotifier.send(ReviewStaffNotifier.without(taskManagerResolver.managersOf(task), event.actorUserId())
                    .stream()
                    .map(managerId -> ReviewStaffNotifier.Notice.builder()
                            .userId(managerId)
                            .type(NotificationType.TASK_STATUS_CHANGED)
                            .title(TITLE_FIX_CONFIRMED)
                            .body(body)
                            .taskId(task.getId())
                            .actorId(event.actorUserId())
                            .email(true)
                            .build())
                    .toList());
        } catch (Exception e) {
            log.error("F07 C3: bridge lỗi (resolve comment / notify manager) cho taskId={}", event.taskId(), e);
        }
    }

    // ================================================================================ RV C1: F8 feedback-done

    /**
     * RV C1 — cạnh "F8 markFeedbackDone" (A2 → A3) và "F8 mở vòng feedback mới" (A4 → A3) của state diagram F07.
     *
     * <p>Admin-only kiểm tường minh: A3 không thuộc {@code CLIENT_FACING}/{@code TERMINAL} nên
     * {@link TaskTransitionGuard} không tự chặn assignee cho đích này. Diagram không vẽ thông báo hay activity nào cho
     * cạnh này, và code không thêm.
     */
    @Override
    @Transactional
    public TaskStatusFlipResponse markFeedbackDone(String callerUserId, String assetId) {
        AssetTaskContext ctx = loadAssetTaskContext(callerUserId, assetId);
        Task task = ctx.task();

        if (!TaskAccessGuard.isAdmin(ctx.callerRole())) {
            throw new AppException(ErrorCode.REVIEW_FEEDBACK_ADMIN_ONLY);
        }
        if (!FEEDBACK_OPEN_FROM.contains(task.getStatus())) {
            throw new AppException(ErrorCode.REVIEW_TASK_NOT_READY_FOR_FEEDBACK);
        }

        String fromStatus = task.getStatus();
        Task updated = flipStatus(task, TaskStatusCatalog.REVIEW_A3, staffButton(callerUserId, assetId));

        AUDIT_LOG.info("event=REVIEW_FEEDBACK_CLOSED userId={} taskId={} workspaceId={} assetId={} from={}",
                callerUserId, task.getId(), task.getWorkspaceId(), assetId, fromStatus);
        return toFlipResponse(updated);
    }

    // ================================================================================ RV C2: confirmTaskHoanTat

    /**
     * RV C2 — cạnh "confirmTaskHoanTat" của state diagram F07: chỉ từ A2 ("đường nội bộ") hoặc A5, và task phải có một
     * asset đang ở status {@code Hoàn tất}. Hoàn tất là terminal nên {@link TaskTransitionGuard} chỉ cho admin. Bấm lại
     * trên task đã Hoàn tất là no-op ({@code Q-RV-9}).
     *
     * <p>Kiểm quyền TRƯỚC điều kiện "có asset đã duyệt", để người ngoài không dò được trạng thái duyệt của task.
     *
     * <p>Không gọi {@code TaskService}: lật qua cùng khuôn {@link #flipStatus} như approve-send, rồi chép đúng nhánh
     * Hoàn tất của {@code TaskServiceImpl} (audit {@code TASK_COMPLETED}, thông báo + thư kèm tiền công). Nếu nhánh đó
     * đổi, đổi cả chỗ này.
     */
    @Override
    @Transactional
    public TaskStatusFlipResponse confirmTaskComplete(String callerUserId, String taskId) {
        TaskAccessGuard.TaskContext tctx = TaskAccessGuard.resolveContext(
                taskRepository, workspaceMemberRepository, callerUserId, taskId, WorkspaceRole.MEMBER);
        Task task = tctx.task();
        Workspace workspace = reviewAccessGuard.requireActiveWorkspace(task.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());

        // Hoàn tất là terminal ⇒ guard chỉ cho admin (non-admin: TASK_NOT_ASSIGNEE / TASK_ADMIN_ONLY_STATUS).
        // RV J1: guard này phải chạy TRƯỚC câu tra "có asset đã duyệt" như javadoc ghi — bản C đặt sau, nên một MEMBER dò được
        // task nào đã có asset ở "Hoàn tất" (1289 khi chưa có, 1129/1130 khi có).
        taskTransitionGuard.ensureCallerAllowed(callerUserId, tctx.callerRole(), task, TaskStatusCatalog.COMPLETED);

        ReviewAsset approvedAsset = approvalEvidence(task)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_TASK_NOT_APPROVED_FOR_COMPLETION));

        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())) {
            // Q-RV-9: bấm lại trên task đã Hoàn tất — không lật, không thư, không audit.
            return toFlipResponse(task);
        }
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            throw new AppException(ErrorCode.REVIEW_TASK_ARCHIVED);
        }
        if (!COMPLETE_FROM.contains(task.getStatus())) {
            throw new AppException(ErrorCode.REVIEW_TASK_NOT_READY_TO_COMPLETE);
        }

        String fromStatus = task.getStatus();
        String approvedAssetId = approvedAsset == NO_ASSET ? null : approvedAsset.getId();
        Task completed = flipStatus(task, TaskStatusCatalog.COMPLETED, staffButton(callerUserId, approvedAssetId));

        // RV C7 đọc dòng này ("Lịch sử trạng thái" của asset). Dòng TaskStatusHistory thì flipStatus đã tự flush
        // (TaskStatusRecorder.changed). A portal-approved task with no file in review has no asset to put it on.
        if (approvedAssetId != null) {
            activityRepository.saveAndFlush(ReviewActivity.builder()
                    .type(ReviewActivityTypes.TASK_COMPLETED_FROM_ASSET)
                    .workspaceId(task.getWorkspaceId())
                    .taskId(taskId)
                    .assetId(approvedAssetId)
                    .actorUserId(callerUserId)
                    .meta(Map.of("fromStatus", fromStatus, "toStatus", TaskStatusCatalog.COMPLETED))
                    .createdAt(LocalDateTime.now(clock))
                    .build());
        }

        // Cùng dòng audit của TaskServiceImpl.updateTaskStatus — mốc F13 · Payroll tính lương theo.
        AUDIT_LOG.info("event=TASK_COMPLETED userId={} taskId={} workspaceId={} assigneeId={} wageVND={} from={} source=review",
                callerUserId, taskId, completed.getWorkspaceId(), completed.getAssigneeId(), completed.getWageVND(), fromStatus);
        notifyAssigneeCompleted(completed, workspace, callerUserId);
        return toFlipResponse(completed);
    }

    /** Stands for "approved, but there is no file to name" — a portal approval of a task with no asset in review. */
    private static final ReviewAsset NO_ASSET = new ReviewAsset();

    /**
     * What lets an admin confirm Hoàn tất (AC16): an asset the client approved on {@code /r/} (stamped Hoàn tất), or the
     * client's approval of the task in the portal ({@code clientReview = APPROVED}, V8 — the portal approves the task,
     * not one file, so no asset carries a stamp). An open task keeps APPROVED only while no newer cut came (V7 clears
     * it), so the mark is current evidence. The asset named on the rows is then the task's newest live file, if any.
     */
    private java.util.Optional<ReviewAsset> approvalEvidence(Task task) {
        java.util.Optional<ReviewAsset> stamped = assetRepository.findFirstByWorkspaceIdAndTaskIdAndStatusIdAndDeletedAtIsNull(
                task.getWorkspaceId(), task.getId(), TaskStatusCatalog.COMPLETED);
        if (stamped.isPresent() || !CLIENT_REVIEW_APPROVED.equals(task.getClientReview())) {
            return stamped;
        }
        return java.util.Optional.of(assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(
                        List.of(task.getWorkspaceId()), List.of(task.getId())).stream()
                .max(java.util.Comparator.comparing(ReviewAsset::getCreatedAt,
                        java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())))
                .orElse(NO_ASSET));
    }

    // ================================================================================ Spec v2 §9.1: a cut is ready

    /** The READY being applied: whose cut, which version, who uploaded it. */
    private record ReadyCut(String taskId, String workspaceId, String assetId, VersionRef version, String uploaderId) {

        /** §14: one row per READY — set off by the uploader, moved by the system, keyed by the version for R8. */
        TaskStatusChange.TaskStatusChangeBuilder row(String from, SwitchCode switchCode) {
            return TaskStatusChange.builder()
                    .taskId(taskId)
                    .from(from)
                    .trigger(TaskStatusHistory.Trigger.VIDEO_READY)
                    .switchCode(switchCode)
                    .actorType(TaskStatusHistory.ActorType.SYSTEM)
                    .actorUserId(uploaderId)
                    .source(TaskStatusHistory.Source.SYSTEM)
                    .assetId(assetId)
                    .versionId(version.versionId())
                    .versionNumber(version.versionNumber())
                    .eventKey(version.versionId());
        }

        /** "bản v3" — what the notices call the cut. */
        String label() {
            return version.versionNumber() == null ? "bản mới" : "bản v" + version.versionNumber();
        }
    }

    /**
     * What V7 did: live links revoked, the "sent to the client" mark cleared, where the task moved ({@code to}, null = no
     * move). {@code consumed}: V7 owned this READY's status part (task in the client group with a live link), so the C1
     * table does not run on top of it.
     */
    private record ClientRevoke(int sharesRevoked, boolean markCleared, String to, boolean consumed) {
        static final ClientRevoke NONE = new ClientRevoke(0, false, null, false);

        boolean touchedTask() {
            return markCleared || consumed;
        }
    }

    /** What the C1 table / T3 did with a READY — decides the managers' notice. */
    private enum ReadyMove { NONE, V1, E1, E1B, T3 }

    private record ReadyResult(ReadyMove move, String to) {
        static final ReadyResult NONE = new ReadyResult(ReadyMove.NONE, null);
    }

    /**
     * A version became head (READY, restore, stack) — spec v2 §9.1 in its own order:
     * <ol>
     *   <li><b>V7, always on</b> (R5, decision 2026-10-03): if the client has this cut's link (task in the client group
     *       with the link sent, or any sent mark), the link is revoked and the mark cleared FIRST, then A5/A7 → A2 and
     *       A6 → A7 when T3 may act for the uploader (what "Confirm fix done" does), else A6 → A2.</li>
     *   <li>Otherwise the <b>C1 table</b>: Đang thực hiện / Revision / A4 / A5 → A2 (V1); Nhận task → Quá hạn (E1);
     *       Quá hạn stays (E1b); A3/A6 → T3's business; A2 stays; closed never moves (R1).</li>
     * </ol>
     * Every move and every skip writes one history row naming the switch and the version (§14, AC53). Replays (R8, AC2):
     * moves are guarded by the status itself, skip rows by their event key, and a READY that already moved this task does
     * nothing at all. Notices go out after commit, once per person, never to the uploader (§11, §15).
     */
    @Override
    @Transactional
    public void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId) {
        syncTaskOnVersionReady(workspaceId, assetId, versionId, uploaderId, true, 0);
    }

    @Override
    @Transactional
    public void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId,
                                       boolean newCut, int linksRevokedEarlier) {
        // findById, not ...AndDeletedAtIsNull: a cut binned between READY and now still names its task for the history row.
        ReviewAsset asset = assetRepository.findById(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null) {
            log.debug("V1: bỏ qua đồng bộ Task cho assetId={} — asset không còn hoặc không gắn task", assetId);
            return;
        }
        VersionRef version = versionRef(versionId);
        ReadyCut cut = new ReadyCut(asset.getTaskId(), workspaceId, assetId, version, uploaderId);
        if (asset.getDeletedAt() != null) {
            // §9.1 step 3 / AC18: binned after READY committed — the task, the client link and everyone are left alone.
            recordTrashedReady(cut);
            return;
        }
        Task task = taskRepository.findByIdAndWorkspaceId(cut.taskId(), workspaceId).orElse(null);
        if (task == null) {
            return;
        }
        AutomationSwitches.Switches switches = automationSwitches.of(workspaceId);
        // Events published LAST: the registry row is a JPA insert that a later clearAutomatically query would drop (F17-1).
        List<Object> afterwards = new ArrayList<>();

        ClientRevoke revoke = revokeClientLinkOnNewCut(task, cut, newCut, linksRevokedEarlier, switches, afterwards);
        ReadyResult result = ReadyResult.NONE;
        if (!revoke.consumed()) {
            Task current = revoke.touchedTask()
                    ? taskRepository.findByIdAndWorkspaceId(cut.taskId(), workspaceId).orElse(null)
                    : task;
            if (current != null && !alreadyMovedBy(current.getId(), versionId)) {
                result = newCut ? applyReadyTable(current, cut, switches, afterwards) : recordHeadChange(current, cut);
            }
        }

        staffNotifier.send(readyNotices(task, cut, revoke, result));
        afterwards.forEach(eventPublisher::publishEvent);
        AUDIT_LOG.info("event=REVIEW_TASK_SYNC_ON_READY taskId={} workspaceId={} assetId={} versionId={} sharesRevoked={} v7To={} move={} to={}",
                cut.taskId(), workspaceId, assetId, versionId, revoke.sharesRevoked(), revoke.to(), result.move(), result.to());
    }

    @Override
    @Transactional
    public void recordReadyOnTrashedVersion(String workspaceId, String assetId, String versionId, String uploaderId) {
        ReviewAsset asset = assetRepository.findById(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null) {
            return;
        }
        recordTrashedReady(new ReadyCut(asset.getTaskId(), workspaceId, assetId, versionRef(versionId), uploaderId));
    }

    /** §9.1 step 3: nothing happens, and the history says why (§14 "bản đã vào thùng rác"). */
    private void recordTrashedReady(ReadyCut cut) {
        Task task = taskRepository.findByIdAndWorkspaceId(cut.taskId(), cut.workspaceId()).orElse(null);
        if (task == null) {
            return;
        }
        String versionId = cut.version().versionId();
        taskStatusRecorder.skipped(cut.row(task.getStatus(), SwitchCode.C1)
                .to(task.getStatus())
                .reason(REASON_TRASHED)
                // Own key: restoring this cut later is a new head change that must still run, not a duplicate of this row.
                .eventKey(versionId == null ? null : "trashed:" + versionId)
                .build(), SkipReason.VERSION_TRASHED);
    }

    /** R8 / AC2: this version's READY already moved the task (a replayed event, a re-run listener). */
    private boolean alreadyMovedBy(String taskId, String versionId) {
        return versionId != null && taskStatusHistoryRepository.existsByTaskIdAndVersionIdAndTriggerAndOutcome(
                taskId, versionId, TaskStatusHistory.Trigger.VIDEO_READY, TaskStatusHistory.Outcome.CHANGED);
    }

    /**
     * §9.2: a head an admin's restore or stack moved is not the editor's submission — no V1, E1, E1b or T3. V7 has
     * already run; the C1 part leaves one row saying why the status stayed (§14 "ghi cả khi KHÔNG đổi").
     */
    private ReadyResult recordHeadChange(Task task, ReadyCut cut) {
        taskStatusRecorder.skipped(cut.row(task.getStatus(), SwitchCode.C1)
                .to(task.getStatus()).reason(REASON_HEAD_CHANGED).build(),
                isClosed(task) ? SkipReason.TASK_CLOSED : SkipReason.OTHER);
        return ReadyResult.NONE;
    }

    /**
     * §9.1 step 4 — V7, always on. State-based, so a replay finds nothing left to do: the links are gone, the mark is
     * cleared and the task has left the client group.
     */
    private ClientRevoke revokeClientLinkOnNewCut(Task task, ReadyCut cut, boolean newCut, int linksRevokedEarlier,
                                                  AutomationSwitches.Switches switches, List<Object> afterwards) {
        String from = task.getStatus();
        boolean sent = task.getClientReview() != null && SENT_CLIENT_REVIEW.contains(task.getClientReview());
        boolean clientGroup = TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(from);
        // R5 / principle 3: whatever happens to the status, the client stops seeing a cut nobody re-approved — every live
        // link that would show it, and the task's own client link while it is with the client. The head's transaction
        // already did this (linksRevokedEarlier); again here for events from before that, a no-op otherwise.
        int sharesRevoked = linksRevokedEarlier + clientLinkRevoker.revoke(cut.workspaceId(), cut.assetId(), task);
        if (!sent && !clientGroup) {
            // Not with the client: only the links go (a link copied at A2, a staff link) — C1 decides the move.
            return new ClientRevoke(sharesRevoked, false, null, false);
        }
        if (isClosed(task)) {
            // R1: a closed or archived task is never rewritten by an event — not its status, not its client mark.
            return new ClientRevoke(sharesRevoked, false, null, false);
        }
        // §9.1 step 4: the "sent to the client" mark goes first, then the move.
        boolean markCleared = sent
                && taskRepository.revokeClientExposure(cut.taskId(), cut.workspaceId(), SENT_CLIENT_REVIEW) > 0;
        if (!clientGroup || (!sent && sharesRevoked == 0)) {
            // Outside the client group (e.g. Revision still marked CHANGES): only the mark goes, C1 decides the move.
            // In the group but never sent (no mark, no live link): nothing to revoke — A5 is then an ordinary V1 case.
            return new ClientRevoke(sharesRevoked, markCleared, null, false);
        }

        String target = TaskStatusCatalog.REVIEW_A2;
        TaskStatusChange t3Move = null;
        if (TaskStatusCatalog.REVIEW_A6.equals(from) && newCut) {
            // Decision 2026-10-03: a revised cut in the client round goes on to A7 when T3 may act for the uploader.
            // Not for a restore or stack: that is no revision anybody submitted (§9.2) — V7's plain A6 → A2.
            TaskStatusChange t3 = cut.row(from, SwitchCode.T3)
                    .to(TaskStatusCatalog.REVIEW_A7).reason(REASON_AUTO_SUBMIT).build();
            SkipReason why = t3SkipReason(task, cut.uploaderId(), switches);
            if (why == null) {
                target = TaskStatusCatalog.REVIEW_A7;
                t3Move = t3;
            } else {
                taskStatusRecorder.skipped(t3, why);
            }
        }
        TaskStatusChange v7 = cut.row(from, SwitchCode.ALWAYS_ON)
                .to(TaskStatusCatalog.REVIEW_A2).reason(REASON_V7).build();

        // Both bulk updates above clear the persistence context — CAS on a fresh read, the status still the one we saw.
        Task fresh = taskRepository.findByIdAndWorkspaceId(cut.taskId(), cut.workspaceId()).orElse(null);
        boolean moved = fresh != null && from.equals(fresh.getStatus()) && !isClosed(fresh)
                && taskRepository.casUpdateStatus(fresh.getId(), target, fresh.getDeadline(),
                Boolean.TRUE.equals(fresh.getIsArchived()), fresh.getProductLink(), fresh.getVersion()) == 1;
        if (!moved) {
            // R7: someone moved it between our read and write — the link is revoked all the same; the move is skipped.
            taskStatusRecorder.skipped(t3Move != null ? t3Move : v7, SkipReason.LOST_OPTIMISTIC_LOCK);
            return new ClientRevoke(sharesRevoked, markCleared, null, true);
        }
        if (t3Move != null) {
            taskStatusRecorder.changed(t3Move);
            // §14: V7 ran (the link is gone) but did not pull the task to A2 — T3 sent it on instead. One row each.
            taskStatusRecorder.skipped(v7.toBuilder()
                    .reason(REASON_V7 + ": client link revoked; T3 submitted the revision instead of A2")
                    .build(), SkipReason.OTHER);
            // What "Confirm fix done" does: open notes resolved. The managers hear it in the revoke notice instead.
            afterwards.add(new ReviewFixConfirmedEvent(cut.workspaceId(), cut.taskId(), cut.assetId(), cut.uploaderId(), false));
        } else {
            taskStatusRecorder.changed(v7);
        }
        AUDIT_LOG.info("event=REVIEW_CLIENT_EXPOSURE_REVOKED taskId={} workspaceId={} assetId={} sharesRevoked={} from={} to={}",
                cut.taskId(), cut.workspaceId(), cut.assetId(), sharesRevoked, from, target);
        return new ClientRevoke(sharesRevoked, markCleared, target, true);
    }

    /** §9.1 step 5 — the C1 table (and T3 for a fix round). Exactly one row per READY. */
    private ReadyResult applyReadyTable(Task task, ReadyCut cut, AutomationSwitches.Switches switches,
                                        List<Object> afterwards) {
        String from = task.getStatus();
        if (isClosed(task)) {
            // R1: an event never reopens a closed or archived task.
            taskStatusRecorder.skipped(cut.row(from, SwitchCode.C1)
                    .to(TaskStatusCatalog.REVIEW_A2).reason(REASON_V1).build(), SkipReason.TASK_CLOSED);
            return ReadyResult.NONE;
        }
        if (FIX_TARGET.containsKey(from)) {
            // A3/A6: a fix round — the cut waits for "Confirm fix done", unless T3 does it (§9.1 table).
            return autoSubmitRevisedVersion(task, cut, switches, afterwards);
        }
        if (TaskStatusCatalog.REVIEW_A2.equals(from)) {
            taskStatusRecorder.skipped(cut.row(from, SwitchCode.C1)
                    .to(TaskStatusCatalog.REVIEW_A2).reason(REASON_V1).build(), SkipReason.ALREADY_IN_STATE);
            return ReadyResult.NONE;
        }
        if (TaskStatusCatalog.OVERDUE.equals(from)) {
            TaskStatusChange e1b = cut.row(from, SwitchCode.C1)
                    .to(TaskStatusCatalog.OVERDUE).reason(REASON_E1B).build();
            if (!switches.c1()) {
                taskStatusRecorder.skipped(e1b, SkipReason.SWITCH_OFF);
                return ReadyResult.NONE;
            }
            // E1b: Quá hạn stays and the managers are told — once: the row is the R8 key (a replay writes nothing).
            return taskStatusRecorder.skipped(e1b, SkipReason.ALREADY_IN_STATE)
                    ? new ReadyResult(ReadyMove.E1B, null) : ReadyResult.NONE;
        }
        String target = V1_FROM.contains(from) ? TaskStatusCatalog.REVIEW_A2
                : E1_FROM.contains(from) ? TaskStatusCatalog.OVERDUE : null;
        if (target == null) {
            // A7 without a live link, the queue, an unknown status: no edge of the table starts here (R2).
            taskStatusRecorder.skipped(cut.row(from, SwitchCode.C1)
                    .to(TaskStatusCatalog.REVIEW_A2).reason(REASON_V1).build(), SkipReason.NOT_A_VALID_PREDECESSOR);
            return ReadyResult.NONE;
        }
        String reason = TaskStatusCatalog.OVERDUE.equals(target) ? REASON_E1 : REASON_V1;
        if (!switches.c1()) {
            // C1 off: the cut is still the newest version and the uploader still hears "vN ready" — the status stays.
            taskStatusRecorder.skipped(cut.row(from, SwitchCode.C1).to(target).reason(reason).build(),
                    SkipReason.SWITCH_OFF);
            return ReadyResult.NONE;
        }
        return moveOnReady(task, cut, target, reason);
    }

    /**
     * V1 / E1: CAS on the task's version, re-reading up to {@link #EVENT_FLIP_ATTEMPTS} times (a concurrent title edit
     * also bumps the version). R2: every re-read checks the status is still a valid predecessor.
     */
    private ReadyResult moveOnReady(Task task, ReadyCut cut, String target, String reason) {
        Set<String> predecessors = TaskStatusCatalog.OVERDUE.equals(target) ? E1_FROM : V1_FROM;
        Task current = task;
        for (int attempt = 1; attempt <= EVENT_FLIP_ATTEMPTS; attempt++) {
            if (attempt > 1) {
                current = taskRepository.findByIdAndWorkspaceId(cut.taskId(), cut.workspaceId()).orElse(null);
                if (current == null) {
                    return ReadyResult.NONE;
                }
                SkipReason why = isClosed(current) ? SkipReason.TASK_CLOSED
                        : target.equals(current.getStatus()) ? SkipReason.ALREADY_IN_STATE
                        : !predecessors.contains(current.getStatus()) ? SkipReason.NOT_A_VALID_PREDECESSOR : null;
                if (why != null) {
                    taskStatusRecorder.skipped(cut.row(current.getStatus(), SwitchCode.C1)
                            .to(target).reason(reason).build(), why);
                    return ReadyResult.NONE;
                }
            }
            String from = current.getStatus();
            // R3': the deadline stays — A2 and Quá hạn both keep it.
            int updated = taskRepository.casUpdateStatus(current.getId(), target, current.getDeadline(),
                    Boolean.TRUE.equals(current.getIsArchived()), current.getProductLink(), current.getVersion());
            if (updated == 1) {
                taskStatusRecorder.changed(cut.row(from, SwitchCode.C1).to(target).reason(reason).build());
                return new ReadyResult(TaskStatusCatalog.OVERDUE.equals(target) ? ReadyMove.E1 : ReadyMove.V1, target);
            }
            log.info("V1: thua CAS lần {} khi lật taskId={} sang {} — đọc lại", attempt, cut.taskId(), target);
        }
        log.warn("V1: bỏ cuộc sau {} lần thua CAS khi lật taskId={} sang {}", EVENT_FLIP_ATTEMPTS, cut.taskId(), target);
        taskStatusRecorder.skipped(cut.row(current.getStatus(), SwitchCode.C1).to(target).reason(reason).build(),
                SkipReason.LOST_OPTIMISTIC_LOCK);
        return ReadyResult.NONE;
    }

    /**
     * §11 for one READY: the managers (§3 — assigner, else every OWNER/ADMIN) hear about a revoked link (always, with
     * email: §7.5), E1/E1b (always, with email) or the move to A2 (in-app per the agency's "internal review requested"
     * default, with email). One notice per person — the revoke notice first, it already says where the task went. The
     * uploader is never among them: they get "vN ready" from the pipeline. T3's notice comes from the fix-confirmed path.
     */
    private List<ReviewStaffNotifier.Notice> readyNotices(Task task, ReadyCut cut, ClientRevoke revoke, ReadyResult result) {
        // "Link khách đã bị thu hồi" only when a link actually died; V7 pulling a task whose link was already revoked by
        // hand only says that the task moved.
        boolean linkRevoked = revoke.sharesRevoked() > 0;
        boolean revoked = linkRevoked || revoke.to() != null;
        boolean v1Allowed = result.move() == ReadyMove.V1 && agencyNotificationDefaults.allows(task.getProfileId(),
                AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED, AgencyNotificationChannel.IN_APP);
        boolean e1 = result.move() == ReadyMove.E1 || result.move() == ReadyMove.E1B;
        if (!revoked && !v1Allowed && !e1) {
            return List.of();
        }
        List<String> managers = ReviewStaffNotifier.without(taskManagerResolver.managersOf(task), cut.uploaderId());
        if (managers.isEmpty()) {
            return List.of();
        }
        User uploader = cut.uploaderId() == null ? null : userRepository.findById(cut.uploaderId()).orElse(null);
        String editor = uploader == null ? "Editor" : "Editor " + nameOf(uploader);
        // Notification.actorId is a FK to User: only a user that still exists may be named as the actor.
        String actorId = uploader == null ? null : uploader.getId();

        String title;
        String body;
        String finalTo = revoke.to() != null ? revoke.to() : result.to();
        if (linkRevoked) {
            title = TITLE_LINK_REVOKED;
            body = capitalize(cut.label()) + " mới lên trong lúc khách đang giữ link duyệt của task: " + task.getTitle()
                    + ". Link khách đã bị thu hồi để khách không thấy bản chưa duyệt."
                    + (finalTo == null ? "" : " Task chuyển → " + finalTo + ".")
                    + " Duyệt lại rồi gửi khách.";
        } else if (revoked) {
            title = TITLE_V7_MOVED + finalTo;
            body = capitalize(cut.label()) + " mới lên trong lúc task đang ở vòng khách duyệt: " + task.getTitle()
                    + ". Task chuyển → " + finalTo + ". Duyệt lại rồi gửi khách.";
        } else if (result.move() == ReadyMove.E1) {
            title = TITLE_E1;
            body = editor + " đã nộp " + cut.label() + " nhưng chưa bấm Bắt đầu. Task chuyển Quá hạn. Task: "
                    + task.getTitle() + ".";
        } else if (result.move() == ReadyMove.E1B) {
            title = TITLE_E1B;
            body = editor + " đã nộp " + cut.label() + " khi task đã Quá hạn. Task: " + task.getTitle() + ".";
        } else {
            title = TITLE_V1;
            body = editor + " đã nộp " + cut.label() + " cho task: " + task.getTitle() + ", cần duyệt.";
        }
        return managers.stream()
                .map(managerId -> ReviewStaffNotifier.Notice.builder()
                        .userId(managerId)
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .title(title)
                        .body(body)
                        .taskId(task.getId())
                        .actorId(actorId)
                        .email(true)
                        .build())
                .toList();
    }

    private static String nameOf(User user) {
        for (String candidate : new String[]{user.getDisplayName(), user.getNickname(), user.getUsername()}) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return user.getId();
    }

    private static String capitalize(String text) {
        return text == null || text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** R1: Hoàn tất / Đã huỷ (both spellings) or archived — no automatic event rewrites it. */
    private static boolean isClosed(Task task) {
        return Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(task.getStatus());
    }

    /** T3 (R11): on, and the uploader could press "Confirm fix done" themselves (the task's editor or an admin). */
    private SkipReason t3SkipReason(Task task, String uploaderId, AutomationSwitches.Switches switches) {
        if (!switches.t3()) {
            return SkipReason.SWITCH_OFF;
        }
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            return SkipReason.TASK_CLOSED;
        }
        boolean allowed = uploaderId != null && (uploaderId.equals(task.getAssigneeId())
                || workspaceMemberRepository.findByUserIdAndWorkspaceId(uploaderId, task.getWorkspaceId())
                .map(m -> TaskAccessGuard.isAdmin(m.getRole())).orElse(false));
        return allowed ? null : SkipReason.NOT_PERMITTED;
    }

    // ================================================================================ thông báo

    /** RV C2 — chép nhánh "E1 hoàn tất" của {@code TaskServiceImpl.sendDeliveryOrStartEvents}: in-app + thư kèm tiền công. */
    private void notifyAssigneeCompleted(Task task, Workspace workspace, String actorUserId) {
        // VX-E18: the agency's defaults for "Task completed".
        boolean inApp = agencyNotificationDefaults.allows(workspace.getProfileId(),
                AgencyNotificationEvent.TASK_COMPLETED, AgencyNotificationChannel.IN_APP);
        boolean mail = agencyNotificationDefaults.allows(workspace.getProfileId(),
                AgencyNotificationEvent.TASK_COMPLETED, AgencyNotificationChannel.EMAIL);
        if (task.getAssigneeId() == null || (!inApp && !mail)) {
            return;
        }
        // saveAndFlush: cổng email CAS claimForEmail theo id — một dòng chưa flush thì update trúng 0 dòng.
        Notification saved = notificationRepository.saveAndFlush(AgencyNotificationDefaults.quietIfInAppOff(Notification.builder()
                .userId(task.getAssigneeId())
                .type(NotificationType.TASK_STATUS_CHANGED)
                .taskId(task.getId())
                .title("Task đã hoàn tất")
                .body("Task: " + task.getTitle() + " trong workspace " + workspace.getName() + " đã được duyệt hoàn tất.")
                .actorId(actorUserId)
                .build(), inApp));
        if (!mail) {
            return;
        }
        notificationEmailGate.maybeSend(saved, email ->
                emailService.sendTaskCompletedEmail(email, task.getTitle(), workspace.getName(), task.getWageVND()));
    }

    // ================================================================================ F08 C6/C7 · spec v2 §9.3/§9.5

    /**
     * V5 (§9.3) — the client pressed "Request changes" on the newest cut. Order inside is deliberate: guard (R1) → the
     * move (CAS on version) → the client mark ({@code clientReview}, guard in its WHERE, no version CAS). The other way
     * round the second statement bumps {@code version} and the CAS loses to itself.
     * <ul>
     *   <li>A5 → A6 (C2); any other open status the manager set while the link was live → Revision (AC12); the deadline
     *       is kept either way (R3').</li>
     *   <li>A6/A7: no move, never back (AC11); Revision: already there; the queue: no editor (R4).</li>
     *   <li>C2 off: the mark is still set, the status is not (skip row SWITCH_OFF).</li>
     *   <li>Hoàn tất / Đã huỷ / archived (R1, AC17): nothing on the task — the caller still saves the note and tells staff.</li>
     *   <li>Never sent (not in the client group, no client mark — a link copied at A2, a staff link): §9.3 does not accept
     *       it at task level — no move, no mark (skip NOT_A_VALID_PREDECESSOR), like the portal.</li>
     * </ul>
     * Every path writes its one history row, the client named by the identity they typed (§14). {@code eventKey} is the
     * decision's identity: the backup listener replays with the same key, so a skip is recorded once.
     */
    @Override
    @Transactional
    public boolean syncTaskOnGuestChangesRequested(String taskId, String guestSessionId, String assetId, String versionId,
                                                   String eventKey) {
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return false;
        }
        String from = task.getStatus();
        TaskStatusChange.TaskStatusChangeBuilder row = guestRow(task, guestSessionId, assetId, versionId, eventKey);
        if (isClosed(task)) {
            taskStatusRecorder.skipped(row.to(TaskStatusCatalog.REVIEW_A6).build(), SkipReason.TASK_CLOSED);
            AUDIT_LOG.info("event=REVIEW_GUEST_CHANGES_REQUESTED taskId={} workspaceId={} guestSessionId={} closed=true",
                    taskId, task.getWorkspaceId(), guestSessionId);
            return false;
        }

        if (!sentToClient(task)) {
            // §9.3 "Chỉ chấp nhận khi": the task is in the client group or carries the "sent to the client" mark — the
            // portal's rule (PortalDerive.wasSentToClient). A live link the task was never sent through (a link copied
            // at A2, a staff link) records the decision on the cut only: no move, no client mark. The caller still saves
            // the note and tells staff.
            taskStatusRecorder.skipped(row.to(guestIntendedTarget(from)).reason(REASON_NOT_SENT).build(),
                    SkipReason.NOT_A_VALID_PREDECESSOR);
            AUDIT_LOG.info("event=REVIEW_GUEST_CHANGES_REQUESTED taskId={} workspaceId={} guestSessionId={} sentToClient=false",
                    taskId, task.getWorkspaceId(), guestSessionId);
            return false;
        }

        boolean changed = false;
        String target = guestChangesTargetStatus(from);
        if (target != null && task.getAssigneeId() == null && !TaskStatusCatalog.REVIEW_A5.equals(from)) {
            // R4: nobody to revise it — a task with no editor is not pulled into Revision (the portal's mayMoveOnChanges).
            taskStatusRecorder.skipped(row.to(target).build(), SkipReason.NOT_A_VALID_PREDECESSOR);
        } else if (target == null) {
            boolean stays = TaskStatusCatalog.REVIEW_A6.equals(from) || TaskStatusCatalog.REVISION.equals(from);
            taskStatusRecorder.skipped(row.to(stays ? from : guestIntendedTarget(from)).build(),
                    stays ? SkipReason.ALREADY_IN_STATE : SkipReason.NOT_A_VALID_PREDECESSOR);
        } else if (!automationSwitches.c2(task.getWorkspaceId())) {
            taskStatusRecorder.skipped(row.to(target).build(), SkipReason.SWITCH_OFF);
        } else {
            changed = flipStatusForGuest(task, target, row);
        }

        // Đóng dấu clientReview KỂ CẢ khi status không lật (A6/A7, C2 tắt): "khách vừa yêu cầu sửa" là sự thật về task
        // bất kể nó đang đứng ở ô nào (§9.3 C2-off: "Task.clientReview = CHANGES recorded"). Guard terminal/archived
        // nằm trong chính câu query.
        int settled = taskRepository.settleGuestClientReview(
                taskId, CLIENT_REVIEW_CHANGES, TaskStatusCatalog.TERMINAL);

        AUDIT_LOG.info("event=REVIEW_GUEST_CHANGES_REQUESTED taskId={} workspaceId={} guestSessionId={} statusChanged={} clientReviewChanged={}",
                taskId, task.getWorkspaceId(), guestSessionId, changed, settled > 0);
        return changed || settled > 0;
    }

    /**
     * C7 (msg#54) / V8 (§9.5): only the client mark — {@code clientReview = APPROVED}, even when the task never went
     * through "send to client". {@code Task.status} is never touched: Hoàn tất locks the editor's pay and is the admin's
     * call (V9, §16). §14 (W1-A 2e): the approval is still on the task's history — one SKIPPED row like the portal's, the
     * client named, the cut and version on it. Written only when the mark changed (a replay of the same decision finds
     * it set and adds nothing) or the task is closed (R1: TASK_CLOSED, de-duplicated by the decision's key).
     */
    @Override
    @Transactional
    public boolean settleTaskOnGuestApproved(String taskId, String guestSessionId, String assetId, String versionId,
                                             String eventKey) {
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return false;
        }
        // Built before the bulk update below, which clears the persistence context.
        TaskStatusChange row = guestRow(task, guestSessionId, assetId, versionId, eventKey)
                .trigger(TaskStatusHistory.Trigger.CLIENT_APPROVE)
                // V8 is no automation: no switch decides it.
                .switchCode(null)
                .to(task.getStatus())
                .reason(REASON_V8)
                .build();
        int settled = taskRepository.settleGuestClientReview(
                taskId, CLIENT_REVIEW_APPROVED, TaskStatusCatalog.TERMINAL);
        if (settled > 0 || isClosed(task)) {
            taskStatusRecorder.skipped(row, isClosed(task) ? SkipReason.TASK_CLOSED : SkipReason.ALREADY_IN_STATE);
        }

        AUDIT_LOG.info("event=REVIEW_GUEST_APPROVED taskId={} workspaceId={} guestSessionId={} clientReviewChanged={}",
                taskId, task.getWorkspaceId(), guestSessionId, settled > 0);
        return settled > 0;
    }

    /** @return where V5 moves a task in this (open) status, or {@code null} when it stays (§9.3, AC11/AC12). */
    private static String guestChangesTargetStatus(String currentStatus) {
        if (TaskStatusCatalog.REVIEW_A5.equals(currentStatus)) {
            return TaskStatusCatalog.REVIEW_A6;
        }
        if (!TaskStatusCatalog.isValidStatus(currentStatus)
                || GUEST_CHANGES_NO_MOVE.contains(currentStatus) || TaskStatusCatalog.TERMINAL.contains(currentStatus)) {
            return null;
        }
        return TaskStatusCatalog.REVISION;
    }

    /**
     * §9.3 — the task was put in front of the client: in the client group, or carrying the client's mark (sent, approved
     * or changes requested; V7 clears it when a new cut revokes the link). Cancelled and archived tasks are closed and
     * handled before this; the {@code /r/} gate refuses them outright.
     */
    private static boolean sentToClient(Task task) {
        return TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(task.getStatus()) || task.getClientReview() != null;
    }

    /** For a skip row: where V5 WOULD have gone from here — A6 for the client round, Revision otherwise. */
    private static String guestIntendedTarget(String currentStatus) {
        return TaskStatusCatalog.CLIENT_REVIEW_GROUP.contains(currentStatus)
                ? TaskStatusCatalog.REVIEW_A6 : TaskStatusCatalog.REVISION;
    }

    /**
     * §14 for a client's decision: who (the client by the name + email they typed — snapshotted now, the GuestSession
     * may be deleted later, FK SET NULL), which cut and version, which switch (C2), and the decision's key for R8.
     */
    private TaskStatusChange.TaskStatusChangeBuilder guestRow(Task task, String guestSessionId, String assetId,
                                                              String versionId, String eventKey) {
        var guest = guestSessionId == null ? null : guestSessionRepository.findById(guestSessionId).orElse(null);
        VersionRef version = versionRef(versionId);
        return TaskStatusChange.builder()
                .taskId(task.getId())
                .from(task.getStatus())
                .trigger(TaskStatusHistory.Trigger.CLIENT_REQUEST_CHANGES)
                // V5: "khách yêu cầu sửa thì task tự đi" là việc của công tắc C2 (§7.4).
                .switchCode(SwitchCode.C2)
                .actorType(TaskStatusHistory.ActorType.CLIENT)
                .guestSessionId(guestSessionId)
                .actorName(guest == null ? null : guest.getName())
                .actorEmail(guest == null ? null : guest.getEmail())
                .source(TaskStatusHistory.Source.GUEST)
                .assetId(assetId)
                .versionId(version.versionId())
                .versionNumber(version.versionNumber())
                .eventKey(eventKey);
    }

    /**
     * Bản của {@link #flipStatus} dành cho khách. Ba khác biệt, cả ba đều có lý do:
     * <ul>
     *   <li><b>Không {@code TaskTransitionGuard.ensureCallerAllowed}</b> — guard đó nhận một
     *       {@code WorkspaceRole}, và khách không có vai trò nào trong workspace. Thẩm quyền của họ
     *       đến từ việc cầm một link còn sống, đã được kiểm ở tầng cổng; luật của
     *       {@link #guestChangesTargetStatus} chính là guard tương đương ở đây (A6 hoặc Revision, không gì khác).</li>
     *   <li><b>Không ném khi thua CAS</b> — xem hợp đồng ở javadoc interface; thua thì ghi dòng bỏ qua (R7).</li>
     *   <li><b>{@code source = GUEST}, {@code changedByUserId = null}</b> (A10, người dùng chốt 2026-08-26).</li>
     * </ul>
     * Deadline giữ nguyên (R3': từ spec v2 Revision cũng giữ hạn chót).
     */
    private boolean flipStatusForGuest(Task task, String targetStatus, TaskStatusChange.TaskStatusChangeBuilder row) {
        int updated = taskRepository.casUpdateStatus(
                task.getId(), targetStatus, task.getDeadline(), Boolean.TRUE.equals(task.getIsArchived()),
                task.getProductLink(), task.getVersion());
        if (updated == 0) {
            log.warn("F08 C6: thua CAS khi lật status task {} sang {} — listener backup (C10) sẽ thử lại",
                    task.getId(), targetStatus);
            taskStatusRecorder.skipped(row.to(targetStatus).build(), SkipReason.LOST_OPTIMISTIC_LOCK);
            return false;
        }
        // TaskStatusRecorder.changed flushes at once — settleGuestClientReview right after is a
        // @Modifying(clearAutomatically) that would otherwise drop the row silently (F06 notifyUploader / F17-1).
        taskStatusRecorder.changed(row.to(targetStatus).build());
        return true;
    }

    // ================================================================================ Chung

    /**
     * loadAssetTaskContext (#17): asset + task + role của caller, MỘT LẦN kiểm quyền duy nhất — asset
     * không tồn tại/đã xoá VÀ caller không phải thành viên workspace của nó trả CÙNG một lỗi
     * (REVIEW_ACCESS_DENIED, IDOR-generic đúng khuôn mọi guard khác của F06/F07), rồi mới an toàn để
     * lộ "no_task"/"archived" — 2 lỗi nghiệp vụ đó chỉ lộ SAU khi đã chứng minh caller có quyền nhìn
     * thấy workspace này.
     */
    private AssetTaskContext loadAssetTaskContext(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId)
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));
        WorkspaceMember member = workspaceMemberRepository
                .findByUserIdAndWorkspaceId(callerUserId, asset.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ACCESS_DENIED));

        if (asset.getTaskId() == null) {
            throw new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK);
        }
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), asset.getWorkspaceId())
                .orElseThrow(() -> new AppException(ErrorCode.REVIEW_ASSET_HAS_NO_TASK));
        if (Boolean.TRUE.equals(task.getIsArchived())) {
            throw new AppException(ErrorCode.REVIEW_TASK_ARCHIVED);
        }
        // F08 F6 (bảng rule × path, 2026-08-26): MỌI caller của method này đều là đường ghi —
        // approveAndSendToClient (lật status Task, tạo share link, GỬI THƯ RA NGOÀI cho khách), confirmFixDone, và
        // từ RV C1 markFeedbackDone. Trước dòng này, một workspace đã nằm trong thùng rác vẫn làm được các việc đó:
        // guard duy nhất ở đây là thành viên + task chưa lưu trữ, không có ai hỏi workspace còn sống
        // không. Đây là ô trống đắt nhất mà bảng rule × path tìm ra.
        Workspace workspace = reviewAccessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return new AssetTaskContext(asset, task, member.getRole());
    }

    /**
     * delegateFlip: CAS status + insert TaskStatusHistory, cùng transaction (#23-24/#39-40). {@code history} mang phần
     * "ai / nguồn / công tắc / bản" của dòng lịch sử (§14); from/to do chính hàm này điền từ cú lật thật.
     */
    private Task flipStatus(Task task, String targetStatus, TaskStatusChange.TaskStatusChangeBuilder history) {
        int updated = taskRepository.casUpdateStatus(
                task.getId(), targetStatus,
                TaskStatusCatalog.requiresNullDeadline(targetStatus) ? null : task.getDeadline(),
                task.getIsArchived(), task.getProductLink(), task.getVersion());
        if (updated == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        Task updatedTask = taskRepository.findById(task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));

        taskStatusRecorder.changed(history.taskId(task.getId()).from(task.getStatus()).to(targetStatus).build());

        return updatedTask;
    }

    /** §14 — a staff member pressed one of the review page's buttons (approve &amp; send, confirm fix, feedback done, Hoàn tất). */
    private static TaskStatusChange.TaskStatusChangeBuilder staffButton(String callerUserId, String assetId) {
        return TaskStatusChange.builder()
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON)
                .actorType(TaskStatusHistory.ActorType.USER)
                .actorUserId(callerUserId)
                .source(TaskStatusHistory.Source.INTERNAL)
                .assetId(assetId);
    }

    // ================================================================================ VX-E06 review automation

    /** How long a client's comments must go quiet before they reopen the task (VX-E06; shown in the settings UI). */
    public static final java.time.Duration REOPEN_DELAY = java.time.Duration.ofMinutes(30);

    static final String REASON_ADVANCE_PARENT = "advanceParentOnOutputsApproved";
    static final String REASON_REOPEN = "reopenAfterClientFeedback";
    static final String REASON_AUTO_SUBMIT = "autoSubmitRevisedVersions";

    @Override
    @Transactional
    public ParentAdvance advanceParentIfAllOutputsApproved(String callerUserId, String assetId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null
                || !workspaceSettingsService.reviewPolicy(asset.getWorkspaceId()).advanceParentOnOutputsApproved()) {
            return ParentAdvance.NOT_APPLICABLE;
        }
        String workspaceId = asset.getWorkspaceId();
        Task task = taskRepository.findByIdAndWorkspaceId(asset.getTaskId(), workspaceId).orElse(null);
        if (task == null || task.getKind() != xyz.hustlytasker.task.entity.TaskKind.PARENT
                || Boolean.TRUE.equals(task.getIsArchived()) || !READY_TO_SEND.contains(task.getStatus())) {
            return ParentAdvance.NOT_APPLICABLE;
        }
        // Required outputs: every live output of the parent. One without the team's approval holds it back.
        java.util.List<ReviewAsset> outputs = assetRepository.findByWorkspaceIdInAndTaskIdInAndDeletedAtIsNull(
                java.util.List.of(workspaceId), java.util.List.of(task.getId()));
        if (outputs.isEmpty() || outputs.stream().anyMatch(o -> !TaskStatusCatalog.COMPLETED.equals(o.getStatusId()))) {
            return ParentAdvance.OUTPUTS_PENDING;
        }
        // The same right as pressing Approve & send: whoever approved last must be allowed to send.
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(m -> TaskAccessGuard.isAdmin(m.getRole())).orElse(false);
        // §14 / AC53: T1 moves the task as the system, set off by this approval; the approver stays on the row. Source
        // stays INTERNAL, as VX-E06 wrote it.
        TaskStatusChange.TaskStatusChangeBuilder t1 = TaskStatusChange.builder()
                .trigger(TaskStatusHistory.Trigger.GUIDED_BUTTON)
                .switchCode(TaskStatusHistory.SwitchCode.T1)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                .actorUserId(callerUserId)
                .source(TaskStatusHistory.Source.INTERNAL)
                .reason(REASON_ADVANCE_PARENT)
                .assetId(assetId);
        if (!reviewSendPolicy.maySendToClient(callerUserId, admin, task)) {
            // R11: the last approver may not send to the client — T1 does not do it for them, and says so.
            taskStatusRecorder.skipped(t1.taskId(task.getId()).from(task.getStatus()).to(TaskStatusCatalog.REVIEW_A5).build(),
                    TaskStatusHistory.SkipReason.NOT_PERMITTED);
            return ParentAdvance.NEEDS_SENDER;
        }

        flipStatus(task, TaskStatusCatalog.REVIEW_A5, t1);
        // The team's approvals were for the internal round; the client decides each output afresh.
        for (ReviewAsset output : outputs) {
            assetRepository.setStatus(output.getId(), null);
        }
        for (ReviewAsset output : outputs) {
            eventPublisher.publishEvent(new TaskSentToClientEvent(workspaceId, task.getId(), output.getId(), callerUserId));
        }
        AUDIT_LOG.info("event=REVIEW_PARENT_ADVANCED userId={} taskId={} workspaceId={} outputs={}",
                callerUserId, task.getId(), workspaceId, outputs.size());
        return ParentAdvance.SENT;
    }

    @Override
    @Transactional
    public boolean reopenAfterClientFeedback(String taskId, String workspaceId) {
        Task task = taskRepository.findByIdAndWorkspaceId(taskId, workspaceId).orElse(null);
        if (task == null || Boolean.TRUE.equals(task.getIsArchived())
                || !TaskStatusCatalog.REVIEW_A5.equals(task.getStatus())
                || !CLIENT_REVIEW_AWAITING.equals(task.getClientReview())) {
            return false;
        }
        int updated = taskRepository.casUpdateStatus(task.getId(), TaskStatusCatalog.REVIEW_A6, task.getDeadline(),
                task.getIsArchived(), task.getProductLink(), task.getVersion());
        TaskStatusChange t2 = TaskStatusChange.builder()
                .taskId(task.getId())
                .from(TaskStatusCatalog.REVIEW_A5)
                .to(TaskStatusCatalog.REVIEW_A6)
                .trigger(TaskStatusHistory.Trigger.CLIENT_SILENCE)
                .switchCode(TaskStatusHistory.SwitchCode.T2)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                .reason(REASON_REOPEN)
                .build();
        if (updated == 0) {
            // Someone moved it in the same instant (§15: the timer racing a client's click); the next run looks again.
            // R7: skipped quietly — and recorded.
            taskStatusRecorder.skipped(t2, TaskStatusHistory.SkipReason.LOST_OPTIMISTIC_LOCK);
            return false;
        }
        // Recorder flushes before the bulk update below (casUpdateStatus clears the context — F17-1).
        taskStatusRecorder.changed(t2);
        taskRepository.settleGuestClientReview(task.getId(), CLIENT_REVIEW_CHANGES, TaskStatusCatalog.TERMINAL);

        // VX-E18: "Client feedback received" (in-app) — the move happens either way; only the notice follows the defaults.
        boolean notify = agencyNotificationDefaults.allows(task.getProfileId(),
                AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, AgencyNotificationChannel.IN_APP);
        String title = "Khách đã góp ý — task mở lại để sửa";
        String body = "Task: " + task.getTitle()
                + " — khách để lại bình luận trên bản gửi duyệt; task tự chuyển sang sửa theo góp ý.";
        if (notify && task.getAssigneeId() != null) {
            notificationRepository.save(Notification.builder()
                    .userId(task.getAssigneeId())
                    .type(NotificationType.TASK_STATUS_CHANGED)
                    .taskId(task.getId())
                    .title(title)
                    .body(body)
                    .build());
        }
        if (notify) {
            taskAdminNotifier.notifyAdmins(workspaceId, NotificationType.TASK_STATUS_CHANGED, title, body, null);
        }
        AUDIT_LOG.info("event=REVIEW_TASK_REOPENED_AFTER_CLIENT_FEEDBACK taskId={} workspaceId={}", task.getId(), workspaceId);
        return true;
    }

    /**
     * VX-E06 / T3 "submit revised versions automatically": a revised cut that has finished processing (this runs on READY,
     * never on upload) does what "Confirm fix done" does — A3 -> A4, A6 -> A7, open feedback resolved, managers told.
     * Only for an uploader who could press that button (admin or the assignee, R11). Idempotent: the status check, the
     * CAS and the replay check of {@link #syncTaskOnVersionReady} make a replayed event a no-op. The deadline stays (R3').
     */
    private ReadyResult autoSubmitRevisedVersion(Task task, ReadyCut cut, AutomationSwitches.Switches switches,
                                                 List<Object> afterwards) {
        String from = task.getStatus();
        String target = FIX_TARGET.get(from);
        // §14 / AC53: the order of t3SkipReason decides which ONE skip reason a READY gets. "Switch off" is worth a row
        // here because T3 would otherwise have acted: the 23/07 "uploaded v2, still Đang sửa" case.
        TaskStatusChange t3 = cut.row(from, SwitchCode.T3).to(target).reason(REASON_AUTO_SUBMIT).build();
        SkipReason why = t3SkipReason(task, cut.uploaderId(), switches);
        if (why != null) {
            taskStatusRecorder.skipped(t3, why);
            return ReadyResult.NONE;
        }
        int updated = taskRepository.casUpdateStatus(task.getId(), target, task.getDeadline(),
                Boolean.TRUE.equals(task.getIsArchived()), task.getProductLink(), task.getVersion());
        if (updated == 0) {
            log.info("VX-E06: auto-submit lost the CAS for taskId={} — left for the editor", task.getId());
            taskStatusRecorder.skipped(t3, SkipReason.LOST_OPTIMISTIC_LOCK);
            return ReadyResult.NONE;
        }
        taskStatusRecorder.changed(t3);
        afterwards.add(new ReviewFixConfirmedEvent(cut.workspaceId(), task.getId(), cut.assetId(), cut.uploaderId()));
        AUDIT_LOG.info("event=REVIEW_REVISION_AUTO_SUBMITTED taskId={} workspaceId={} assetId={} toStatus={}",
                task.getId(), cut.workspaceId(), cut.assetId(), target);
        return new ReadyResult(ReadyMove.T3, target);
    }

    private static TaskStatusFlipResponse toFlipResponse(Task task) {
        return TaskStatusFlipResponse.builder()
                .taskId(task.getId())
                .status(task.getStatus())
                .clientReview(task.getClientReview())
                .productLink(task.getProductLink())
                .version(task.getVersion())
                .build();
    }
}
