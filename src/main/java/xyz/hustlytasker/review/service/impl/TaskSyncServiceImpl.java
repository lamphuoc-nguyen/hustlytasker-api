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
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ShareLinkRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.util.ReviewActivityTypes;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.time.Clock;
import java.time.LocalDateTime;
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
     * F08 C6 — tập status mà một cú "Request changes" của khách được phép kéo về {@code Revision}.
     *
     * <p><b>ĐÚNG MỘT giá trị, và đó là kết luận của A0 chứ không phải một sự thiếu sót.</b> Câu chữ
     * của sequence F08 ("từ trạng thái khác thì fallback Revision") đọc theo nghĩa đen sẽ mâu thuẫn
     * với chính state diagram của F07 ("A6 chỉ tới được từ A5; khách bấm request-changes khi đang ở
     * A6/A7 là no-op"). §5.6(b) đã gỡ mâu thuẫn đó bằng cách đọc lại state diagram F07 theo toạ độ:
     * ở đó có ĐÚNG MỘT cạnh khách-đẩy-vào-A6 ({@code A5 → A6}), và cạnh fallback-về-Revision duy
     * nhất xuất phát từ {@code Đang thực hiện} — tức trường hợp hẹp "task chưa từng nộp video mà
     * khách đã phản hồi" (di sản), KHÔNG phải "mọi status không phải A5". Người dùng đã xác nhận
     * cách đọc này 2026-08-26 trước khi C6 được viết.
     *
     * <p>Hệ quả cần nhớ: {@code A6}/{@code A7} rơi xuống nhánh no-op — khách bấm request-changes lần
     * hai KHÔNG kéo task đang ở A6 về Revision.
     */
    private static final Set<String> GUEST_REVISION_FALLBACK = Set.of(TaskStatusCatalog.IN_PROGRESS);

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
     * RV-B — khách đang cầm một link SỐNG: đã gửi mà chưa quyết ({@code AWAITING}) hoặc đã yêu cầu sửa và
     * vẫn đang xem cùng link ({@code CHANGES}). {@code APPROVED}/null là đã khép, không có gì để thu hồi.
     */
    private static final Set<String> LIVE_CLIENT_REVIEW = Set.of(CLIENT_REVIEW_AWAITING, CLIENT_REVIEW_CHANGES);

    /** RV-B — ba status "phía khách" mà một head mới phải kéo về duyệt nội bộ (cạnh A5 → A2 của state F07). */
    private static final Set<String> CLIENT_PHASE = Set.of(
            TaskStatusCatalog.REVIEW_A5, TaskStatusCatalog.REVIEW_A6, TaskStatusCatalog.REVIEW_A7);

    /** RV-B — số lần đọc-lại-rồi-CAS khi cú lật do sự kiện thua một update đồng thời (xem syncTaskFromReviewEvent). */
    private static final int EVENT_FLIP_ATTEMPTS = 3;

    /** RV-B — thông báo nộp video, cùng giọng nhánh "Editor đã nộp sản phẩm" của {@code TaskServiceImpl}. */
    static final String SUBMITTED_NOTIFICATION_TITLE = "Editor đã nộp video";

    /** RV H2 ({@code Q-RV-20}) — ảnh READY cũng đi đường này; nói đúng loại sản phẩm, không gọi ảnh là video. */
    static final String SUBMITTED_IMAGE_NOTIFICATION_TITLE = "Editor đã nộp ảnh";

    private final ReviewAssetRepository assetRepository;
    private final ReviewActivityRepository activityRepository;
    private final ReviewCommentRepository commentRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskRepository taskRepository;
    private final TaskStatusHistoryRepository taskStatusHistoryRepository;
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
    private final Clock clock;

    private record AssetTaskContext(ReviewAsset asset, Task task, WorkspaceRole callerRole) {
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

        Task updated = flipStatus(task, TaskStatusCatalog.REVIEW_A5, callerUserId, TaskStatusHistory.Source.INTERNAL);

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

        Task updated = flipStatus(task, targetStatus, callerUserId, TaskStatusHistory.Source.INTERNAL);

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
            // #42: TaskAdminNotifier tự publish một event AFTER_COMMIT khác — chạy sau khi listener
            // NÀY (đang REQUIRES_NEW) commit, không lồng transaction.
            taskAdminNotifier.notifyAdmins(event.workspaceId(), NotificationType.TASK_STATUS_CHANGED,
                    "Editor đã xác nhận sửa xong feedback",
                    "Task vừa được cập nhật sau khi sửa feedback, cần xem lại.",
                    event.actorUserId());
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
        Task updated = flipStatus(task, TaskStatusCatalog.REVIEW_A3, callerUserId, TaskStatusHistory.Source.INTERNAL);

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

        ReviewAsset approvedAsset = assetRepository
                .findFirstByWorkspaceIdAndTaskIdAndStatusIdAndDeletedAtIsNull(
                        task.getWorkspaceId(), taskId, TaskStatusCatalog.COMPLETED)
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
        Task completed = flipStatus(task, TaskStatusCatalog.COMPLETED, callerUserId, TaskStatusHistory.Source.INTERNAL);

        // RV C7 đọc dòng này ("Lịch sử trạng thái" của asset). saveAndFlush đẩy luôn dòng TaskStatusHistory mà
        // flipStatus vừa save().
        activityRepository.saveAndFlush(ReviewActivity.builder()
                .type(ReviewActivityTypes.TASK_COMPLETED_FROM_ASSET)
                .workspaceId(task.getWorkspaceId())
                .taskId(taskId)
                .assetId(approvedAsset.getId())
                .actorUserId(callerUserId)
                .meta(Map.of("fromStatus", fromStatus, "toStatus", TaskStatusCatalog.COMPLETED))
                .createdAt(LocalDateTime.now(clock))
                .build());

        // Cùng dòng audit của TaskServiceImpl.updateTaskStatus — mốc F13 · Payroll tính lương theo.
        AUDIT_LOG.info("event=TASK_COMPLETED userId={} taskId={} workspaceId={} assigneeId={} wageVND={} from={} source=review",
                callerUserId, taskId, completed.getWorkspaceId(), completed.getAssigneeId(), completed.getWageVND(), fromStatus);
        notifyAssigneeCompleted(completed, workspace, callerUserId);
        return toFlipResponse(completed);
    }

    // ================================================================================ RV-B: F7 Mux READY

    /**
     * VX-E08: no automatic move to A2 any more (see the interface). Only a revoked client link moves the task — back to
     * internal review — and only then is the manager told here; an ordinary upload is announced when the editor submits
     * it ({@code TaskServiceImpl.sendDeliveryOrStartEvents}).
     */
    @Override
    @Transactional
    public void syncTaskOnVersionReady(String workspaceId, String assetId, String versionId, String uploaderId) {
        ReviewAsset asset = assetRepository.findByIdAndDeletedAtIsNull(assetId).orElse(null);
        if (asset == null || asset.getTaskId() == null) {
            // Asset vào thùng rác / gỡ khỏi task giữa lúc READY commit và lúc listener chạy. Bình thường.
            log.debug("RV-B: bỏ qua đồng bộ Task cho assetId={} — asset không còn sống hoặc không gắn task", assetId);
            return;
        }
        String taskId = asset.getTaskId();

        String resetFrom = revokeClientExposureOnNewVersion(taskId, assetId, workspaceId);
        autoSubmitRevisedVersion(taskId, workspaceId, assetId, uploaderId);

        if (resetFrom != null) {
            notifyManagerOfSubmission(taskId, workspaceId, uploaderId, asset.getMediaKind());
        }

        AUDIT_LOG.info("event=REVIEW_TASK_SYNC_ON_READY taskId={} workspaceId={} assetId={} versionId={} resetFrom={}",
                taskId, workspaceId, assetId, versionId, resetFrom);
    }

    /**
     * Hai điểm cần biết:
     * <ul>
     *   <li><b>CAS theo {@code version}</b> (khuôn {@code casUpdateStatus} của cả dự án): một lượt sửa tiêu đề đồng
     *       thời cũng làm thua, nên bù bằng {@link #EVENT_FLIP_ATTEMPTS} lần đọc-lại.</li>
     *   <li><b>Ghi {@code TaskStatusHistory} {@code source=SYSTEM}</b> như mọi cú lật review khác; deadline theo
     *       {@link TaskStatusCatalog#requiresNullDeadline} (F04 D2).</li>
     * </ul>
     */
    @Override
    @Transactional
    public EventFlip syncTaskFromReviewEvent(String taskId, String workspaceId, String targetStatus) {
        if (!TaskStatusCatalog.isValidStatus(targetStatus)) {
            log.error("RV-B: syncTaskFromReviewEvent với status không hợp lệ '{}' cho taskId={}", targetStatus, taskId);
            return new EventFlip(false, null, null);
        }
        for (int attempt = 1; attempt <= EVENT_FLIP_ATTEMPTS; attempt++) {
            Task task = taskRepository.findByIdAndWorkspaceId(taskId, workspaceId).orElse(null);
            if (task == null) {
                log.warn("RV-B: task {} không còn trong workspace {} — bỏ qua đồng bộ", taskId, workspaceId);
                return new EventFlip(false, null, null);
            }
            String from = task.getStatus();
            // F07 state note: sự kiện review KHÔNG BAO GIỜ tự lật task terminal. TERMINAL chứa cả hai
            // chính tả của "đã huỷ".
            if (Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(from)) {
                return new EventFlip(false, from, null);
            }
            if (targetStatus.equals(from)) {
                return new EventFlip(false, from, targetStatus);
            }
            Set<String> predecessors = TaskStatusCatalog.REVIEW_EVENT_PREDECESSORS.get(targetStatus);
            if (predecessors != null && !predecessors.contains(from)) {
                // Webhook tới trễ không được kéo một task đã đi tiếp lùi lại một bước.
                log.info("RV-B: guard tiền nhiệm chặn {} → {} cho taskId={}", from, targetStatus, taskId);
                return new EventFlip(false, from, null);
            }
            int updated = taskRepository.casUpdateStatus(
                    task.getId(),
                    targetStatus,
                    TaskStatusCatalog.requiresNullDeadline(targetStatus) ? null : task.getDeadline(),
                    task.getIsArchived(),
                    task.getProductLink(),
                    task.getVersion());
            if (updated == 1) {
                // saveAndFlush: casUpdateStatus là @Modifying(clearAutomatically) — một persist chưa flush
                // trước câu bulk kế tiếp sẽ biến mất im lặng (bài học notifyUploader / F17-1).
                taskStatusHistoryRepository.saveAndFlush(TaskStatusHistory.builder()
                        .taskId(task.getId())
                        .fromStatus(from)
                        .toStatus(targetStatus)
                        .changedByUserId(null)
                        .source(TaskStatusHistory.Source.SYSTEM)
                        .createdAt(LocalDateTime.now(clock))
                        .build());
                return new EventFlip(true, from, targetStatus);
            }
            log.info("RV-B: thua CAS lần {} khi lật taskId={} sang {} — đọc lại", attempt, taskId, targetStatus);
        }
        log.warn("RV-B: bỏ cuộc sau {} lần thua CAS khi lật taskId={} sang {}", EVENT_FLIP_ATTEMPTS, taskId, targetStatus);
        return new EventFlip(false, null, null);
    }

    /**
     * Cạnh A5 → A2 "revokeClientExposureOnNewVersion" của state diagram F07.
     *
     * <p>Head mới của asset chưa được duyệt lại, mà {@code /r/} phục vụ head ⇒ nếu khách đang cầm link
     * sống thì phải (1) thu hồi mọi link còn sống chứa asset, (2) xoá tín hiệu {@code clientReview}, và
     * (3) kéo task đang ở A5/A6/A7 về A2.
     *
     * <p>Không nuốt lỗi: hàm này chạy trong transaction của listener bền; ném ra thì cả lượt rollback và sự kiện ở
     * trạng thái chưa hoàn tất — tốt hơn một nửa thao tác đã ghi.
     */
    @Override
    @Transactional
    public String revokeClientExposureOnNewVersion(String taskId, String assetId, String workspaceId) {
        Task task = taskRepository.findByIdAndWorkspaceId(taskId, workspaceId).orElse(null);
        // Kiểm null TRƯỚC contains: Set.of(...).contains(null) ném NPE chứ không trả false — và clientReview null
        // là trạng thái của MỌI task chưa từng gửi khách. Test RV-B bắt được đúng lỗi này ở lượt chạy đầu (RV-18).
        if (task == null || task.getClientReview() == null || !LIVE_CLIENT_REVIEW.contains(task.getClientReview())) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int sharesRevoked = shareLinkRepository.revokeLiveSharesContainingAsset(workspaceId, assetId, now);

        String from = task.getStatus();
        String resetFrom = null;
        if (CLIENT_PHASE.contains(from) && !TaskStatusCatalog.TERMINAL.contains(from)) {
            int reset = taskRepository.revokeClientExposureAndResetStatus(
                    taskId, workspaceId, from, TaskStatusCatalog.REVIEW_A2, LIVE_CLIENT_REVIEW);
            if (reset == 1) {
                taskStatusHistoryRepository.saveAndFlush(TaskStatusHistory.builder()
                        .taskId(taskId)
                        .fromStatus(from)
                        .toStatus(TaskStatusCatalog.REVIEW_A2)
                        .changedByUserId(null)
                        .source(TaskStatusHistory.Source.SYSTEM)
                        .reason("revokeClientExposureOnNewVersion")
                        .createdAt(now)
                        .build());
                resetFrom = from;
            }
        }
        if (resetFrom == null) {
            // Status không ở phía khách (vd A2 đang có clientReview CHANGES từ fallback), hoặc đã đổi dưới
            // chân ta giữa lượt đọc và lượt ghi: vẫn phải xoá tín hiệu khách.
            taskRepository.revokeClientExposure(taskId, workspaceId, LIVE_CLIENT_REVIEW);
        }

        AUDIT_LOG.info("event=REVIEW_CLIENT_EXPOSURE_REVOKED taskId={} workspaceId={} assetId={} sharesRevoked={} resetFrom={}",
                taskId, workspaceId, assetId, sharesRevoked, resetFrom);
        return resetFrom;
    }

    // ================================================================================ thông báo

    /**
     * Khuôn nhánh "Editor đã nộp sản phẩm" của {@code TaskServiceImpl.sendDeliveryOrStartEvents}: in-app cho
     * {@code assignedById}, không có thì mọi OWNER/ADMIN qua {@link TaskAdminNotifier} (F05 A3). Người up là actor —
     * họ đã có {@code VIDEO_VERSION_UPLOADED}, không báo họ lần hai.
     */
    private void notifyManagerOfSubmission(String taskId, String workspaceId, String uploaderId,
                                           xyz.hustlytasker.review.entity.ReviewMediaKind mediaKind) {
        Task task = taskRepository.findById(taskId).orElse(null);
        // VX-E18: "Internal review requested" (in-app) — unless the agency switched it off.
        if (task == null || !agencyNotificationDefaults.allows(task.getProfileId(),
                AgencyNotificationEvent.INTERNAL_REVIEW_REQUESTED, AgencyNotificationChannel.IN_APP)) {
            return;
        }
        boolean image = mediaKind == xyz.hustlytasker.review.entity.ReviewMediaKind.IMAGE;
        String title = image ? SUBMITTED_IMAGE_NOTIFICATION_TITLE : SUBMITTED_NOTIFICATION_TITLE;
        String body = (image ? "Editor đã nộp ảnh cho task: " : "Editor đã nộp video cho task: ")
                + task.getTitle() + ", cần duyệt.";
        if (task.getAssignedById() != null) {
            if (!task.getAssignedById().equals(uploaderId)) {
                notificationRepository.save(Notification.builder()
                        .userId(task.getAssignedById())
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .taskId(taskId)
                        .title(title)
                        .body(body)
                        .actorId(uploaderId)
                        .build());
            }
        } else {
            taskAdminNotifier.notifyAdmins(workspaceId, NotificationType.TASK_STATUS_CHANGED,
                    title, body, uploaderId);
        }
    }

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

    // ================================================================================ F08 C6/C7

    /**
     * C6 (msg#50-51). Thứ tự bên trong là cố ý: guard terminal/archived → lật status (CAS theo
     * version) → đóng dấu {@code clientReview} (guard nằm trong WHERE, không CAS theo version).
     * Đảo lại thì câu thứ hai bơm {@code version} lên và câu CAS thứ nhất tự thua chính nó.
     */
    @Override
    @Transactional
    public boolean syncTaskOnGuestChangesRequested(String taskId, String guestSessionId) {
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null || !isGuestWritable(task)) {
            return false;
        }

        boolean changed = false;
        String target = guestChangesTargetStatus(task.getStatus());
        if (target != null) {
            changed = flipStatusForGuest(task, target, guestSessionId);
        }

        // Đóng dấu clientReview KỂ CẢ khi status không lật (vd task đang ở A7): msg#51 liệt kê cả hai
        // dưới cùng một nhánh request_changes, và "khách vừa yêu cầu sửa" là sự thật về task bất kể
        // nó đang đứng ở ô nào. Guard terminal/archived nằm trong chính câu query.
        int settled = taskRepository.settleGuestClientReview(
                taskId, CLIENT_REVIEW_CHANGES, TaskStatusCatalog.TERMINAL);

        AUDIT_LOG.info("event=REVIEW_GUEST_CHANGES_REQUESTED taskId={} workspaceId={} guestSessionId={} statusChanged={} clientReviewChanged={}",
                taskId, task.getWorkspaceId(), guestSessionId, changed, settled > 0);
        return changed || settled > 0;
    }

    /** C7 (msg#54). Chỉ một câu update có guard — không đụng {@code Task.status}, xem javadoc interface. */
    @Override
    @Transactional
    public boolean settleTaskOnGuestApproved(String taskId, String guestSessionId) {
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null) {
            return false;
        }
        int settled = taskRepository.settleGuestClientReview(
                taskId, CLIENT_REVIEW_APPROVED, TaskStatusCatalog.TERMINAL);

        AUDIT_LOG.info("event=REVIEW_GUEST_APPROVED taskId={} workspaceId={} guestSessionId={} clientReviewChanged={}",
                taskId, task.getWorkspaceId(), guestSessionId, settled > 0);
        return settled > 0;
    }

    /**
     * §4 luật cuối + F07: một sự kiện review KHÔNG BAO GIỜ lật một task đã kết thúc vòng đời hoặc đã
     * lưu trữ. {@code TERMINAL} chứa CẢ HAI chính tả của "đã huỷ" — dùng nó thay vì so sánh với
     * {@code CANCELLED}, nếu không một dòng dữ liệu di sản mang chính tả cũ sẽ vô hình với guard này
     * (đúng phát hiện #2 của {@code TaskStatusCatalog}).
     */
    private static boolean isGuestWritable(Task task) {
        return !Boolean.TRUE.equals(task.getIsArchived())
                && !TaskStatusCatalog.TERMINAL.contains(task.getStatus());
    }

    /** @return status đích, hoặc {@code null} nếu cú bấm này là no-op với task đang ở status đó. */
    private static String guestChangesTargetStatus(String currentStatus) {
        if (TaskStatusCatalog.REVIEW_A5.equals(currentStatus)) {
            return TaskStatusCatalog.REVIEW_A6;
        }
        if (GUEST_REVISION_FALLBACK.contains(currentStatus)) {
            return TaskStatusCatalog.REVISION;
        }
        return null;
    }

    /**
     * Bản của {@link #flipStatus} dành cho khách. Ba khác biệt, cả ba đều có lý do:
     * <ul>
     *   <li><b>Không {@code TaskTransitionGuard.ensureCallerAllowed}</b> — guard đó nhận một
     *       {@code WorkspaceRole}, và khách không có vai trò nào trong workspace. Thẩm quyền của họ
     *       đến từ việc cầm một link còn sống, đã được kiểm ở tầng cổng; luật hẹp của
     *       {@link #guestChangesTargetStatus} chính là guard tương đương ở đây (khách chỉ đi được
     *       đúng hai cạnh, không phải mọi cạnh).</li>
     *   <li><b>Không ném khi thua CAS</b> — xem hợp đồng ở javadoc interface.</li>
     *   <li><b>{@code source = GUEST}, {@code changedByUserId = null}</b> (A10, người dùng chốt
     *       2026-08-26): đây là những dòng đầu tiên và duy nhất trong hệ dùng
     *       {@code changedByGuestSessionId}. Cột và giá trị enum đã được F07 tạo sẵn cho đúng chỗ này.</li>
     * </ul>
     */
    private boolean flipStatusForGuest(Task task, String targetStatus, String guestSessionId) {
        int updated = taskRepository.casUpdateStatus(
                task.getId(), targetStatus, task.getDeadline(), task.getIsArchived(),
                task.getProductLink(), task.getVersion());
        if (updated == 0) {
            log.warn("F08 C6: thua CAS khi lật status task {} sang {} — listener backup (C10) sẽ thử lại",
                    task.getId(), targetStatus);
            return false;
        }
        // saveAndFlush, KHÔNG phải save — khác nhánh nhân viên ở flipStatus() bên dưới, và khác vì
        // một lý do cụ thể: NGAY SAU lời gọi này, syncTaskOnGuestChangesRequested còn chạy tiếp
        // settleGuestClientReview, một @Modifying(clearAutomatically = true). clear() xoá cả hàng
        // đợi persist chưa flush, nên dòng lịch sử này sẽ biến mất trong im lặng — không lỗi, không
        // log, chỉ là một task đổi status mà không có dòng audit nào. Đúng con bug đã tốn 2 test của
        // F06 (ReviewPipelineServiceImpl.notifyUploader). flipStatus() của F07 dùng save() được vì
        // sau nó không còn câu @Modifying nào trong cùng transaction.
        taskStatusHistoryRepository.saveAndFlush(TaskStatusHistory.builder()
                .taskId(task.getId())
                .fromStatus(task.getStatus())
                .toStatus(targetStatus)
                .changedByUserId(null)
                .changedByGuestSessionId(guestSessionId)
                .source(TaskStatusHistory.Source.GUEST)
                .createdAt(LocalDateTime.now(clock))
                .build());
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

    /** delegateFlip: CAS status + insert TaskStatusHistory, cùng transaction (#23-24/#39-40). */
    private Task flipStatus(Task task, String targetStatus, String callerUserId, TaskStatusHistory.Source source) {
        return flipStatus(task, targetStatus, callerUserId, source, null);
    }

    /** {@code reason} names the automation that moved the task (VX-E06), so its history says why nobody pressed a button. */
    private Task flipStatus(Task task, String targetStatus, String callerUserId, TaskStatusHistory.Source source,
                            String reason) {
        int updated = taskRepository.casUpdateStatus(
                task.getId(), targetStatus,
                TaskStatusCatalog.requiresNullDeadline(targetStatus) ? null : task.getDeadline(),
                task.getIsArchived(), task.getProductLink(), task.getVersion());
        if (updated == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }
        Task updatedTask = taskRepository.findById(task.getId())
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));

        taskStatusHistoryRepository.save(TaskStatusHistory.builder()
                .taskId(task.getId())
                .fromStatus(task.getStatus())
                .toStatus(targetStatus)
                .changedByUserId(callerUserId)
                .source(source)
                .reason(reason)
                .createdAt(LocalDateTime.now(clock))
                .build());

        return updatedTask;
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
        if (!reviewSendPolicy.maySendToClient(callerUserId, admin, task)) {
            return ParentAdvance.NEEDS_SENDER;
        }

        flipStatus(task, TaskStatusCatalog.REVIEW_A5, callerUserId, TaskStatusHistory.Source.INTERNAL, REASON_ADVANCE_PARENT);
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
        if (updated == 0) {
            // Someone moved it in the same instant; the next run looks again.
            return false;
        }
        // saveAndFlush before the bulk update below (casUpdateStatus clears the context — F17-1).
        taskStatusHistoryRepository.saveAndFlush(TaskStatusHistory.builder()
                .taskId(task.getId())
                .fromStatus(TaskStatusCatalog.REVIEW_A5)
                .toStatus(TaskStatusCatalog.REVIEW_A6)
                .source(TaskStatusHistory.Source.SYSTEM)
                .reason(REASON_REOPEN)
                .createdAt(LocalDateTime.now(clock))
                .build());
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
     * VX-E06 "submit revised versions automatically": a revised cut that has finished processing (this runs on READY,
     * never on upload) does what "Confirm fix done" does — A3 -> A4, A6 -> A7, open feedback resolved, managers told.
     * Only for an uploader who could press that button (admin or the assignee). Idempotent: the status check and the
     * CAS make a replayed event a no-op; the history row (source SYSTEM, reason) records what ran.
     */
    private void autoSubmitRevisedVersion(String taskId, String workspaceId, String assetId, String uploaderId) {
        if (uploaderId == null || !workspaceSettingsService.reviewPolicy(workspaceId).autoSubmitRevisedVersions()) {
            return;
        }
        Task task = taskRepository.findByIdAndWorkspaceId(taskId, workspaceId).orElse(null);
        if (task == null || Boolean.TRUE.equals(task.getIsArchived())) {
            return;
        }
        String target = FIX_TARGET.get(task.getStatus());
        if (target == null) {
            return;
        }
        boolean allowed = uploaderId.equals(task.getAssigneeId())
                || workspaceMemberRepository.findByUserIdAndWorkspaceId(uploaderId, workspaceId)
                .map(m -> TaskAccessGuard.isAdmin(m.getRole())).orElse(false);
        if (!allowed) {
            return;
        }
        int updated = taskRepository.casUpdateStatus(task.getId(), target,
                TaskStatusCatalog.requiresNullDeadline(target) ? null : task.getDeadline(),
                task.getIsArchived(), task.getProductLink(), task.getVersion());
        if (updated == 0) {
            log.info("VX-E06: auto-submit lost the CAS for taskId={} — left for the editor", taskId);
            return;
        }
        taskStatusHistoryRepository.saveAndFlush(TaskStatusHistory.builder()
                .taskId(task.getId())
                .fromStatus(task.getStatus())
                .toStatus(target)
                .changedByUserId(uploaderId)
                .source(TaskStatusHistory.Source.SYSTEM)
                .reason(REASON_AUTO_SUBMIT)
                .createdAt(LocalDateTime.now(clock))
                .build());
        eventPublisher.publishEvent(new ReviewFixConfirmedEvent(workspaceId, task.getId(), assetId, uploaderId));
        AUDIT_LOG.info("event=REVIEW_REVISION_AUTO_SUBMITTED taskId={} workspaceId={} assetId={} toStatus={}",
                taskId, workspaceId, assetId, target);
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
