package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.review.config.ReviewProperties;
import xyz.hustlytasker.review.dto.response.TaskStatusFlipResponse;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.event.ReviewFixConfirmedEvent;
import xyz.hustlytasker.review.event.TaskSentToClientEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.util.ReviewAccessGuard;
import xyz.hustlytasker.review.service.SharesService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskTransitionGuard;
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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskSyncServiceImpl implements TaskSyncService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private static final String ACTIVITY_TASK_SENT_TO_CLIENT = "TASK_SENT_TO_CLIENT";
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

    private final ReviewAssetRepository assetRepository;
    private final ReviewActivityRepository activityRepository;
    private final ReviewCommentRepository commentRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final TaskRepository taskRepository;
    private final TaskStatusHistoryRepository taskStatusHistoryRepository;
    private final TaskTransitionGuard taskTransitionGuard;
    private final ReviewAccessGuard reviewAccessGuard;
    // F17 F: cả hai caller của loadAssetTaskContext đều là đường ghi (duyệt & gửi khách — tạo ShareLink qua
    // SharesService; xác nhận sửa xong) — bảng rule × path hàng "share/decision". Guard ở đây, không ở
    // SharesService: getOrCreatePrimaryShareForAsset chạy REQUIRES_NEW trong listener AFTER_COMMIT, ném ở đó bị nuốt.
    private final xyz.hustlytasker.billing.service.EntitlementsService entitlementsService;
    private final TaskAdminNotifier taskAdminNotifier;
    private final SharesService sharesService;
    private final GuestSubscriptionService guestSubscriptionService;
    private final ReviewProperties reviewProperties;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    private record AssetTaskContext(ReviewAsset asset, Task task, WorkspaceRole callerRole) {
    }

    // ================================================================================ C2

    @Override
    @Transactional
    public TaskStatusFlipResponse approveAndSendToClient(String callerUserId, String assetId) {
        AssetTaskContext ctx = loadAssetTaskContext(callerUserId, assetId);
        Task task = ctx.task();

        // msg#21 trước msg#22 (y=1342 < y=1431) — guard quyền trước, guard trạng thái sau.
        taskTransitionGuard.ensureCallerAllowed(callerUserId, ctx.callerRole(), task, TaskStatusCatalog.REVIEW_A5);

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
            // #27
            activityRepository.save(ReviewActivity.builder()
                    .type(ACTIVITY_TASK_SENT_TO_CLIENT)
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
                task.getWorkspaceId(), task.getId(), ctx.asset().getCurrentVersionId(), callerUserId));

        return toFlipResponse(updated);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onReviewFixConfirmed(ReviewFixConfirmedEvent event) {
        try {
            // #41: best-effort — asset chưa từng có version (không nên xảy ra ở A3/A6, nhưng không NPE).
            if (event.versionId() != null) {
                commentRepository.resolveAllOpenRootComments(
                        event.versionId(), LocalDateTime.now(clock), event.actorUserId());
            }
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
            // "giữ deadline" — nhãn của chính cạnh fallback trong state diagram F07. Đây là điểm F08
            // LỆCH có chủ ý khỏi TaskStatusCatalog.requiresNullDeadline(REVISION) mà D1 của F04 áp
            // dụng khi NHÂN VIÊN đổi status: ở đó null hoá deadline là để cron E5 không đánh "Quá
            // hạn" cho task đã nộp. Ở đây không có rủi ro đó — OVERDUE_ELIGIBLE chỉ chứa
            // "Đang thực hiện", nên một task đã sang Revision không nằm trong tầm quét của E5 dù
            // deadline còn nguyên. Giữ deadline mới là hành vi khách/quản lý nhìn thấy ở hệ cũ (§1.1).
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
        // F08 F6 (bảng rule × path, 2026-08-26): CẢ HAI caller của method này đều là đường ghi —
        // approveAndSendToClient (lật status Task, tạo share link, GỬI THƯ RA NGOÀI cho khách) và
        // confirmFixDone. Trước dòng này, một workspace đã nằm trong thùng rác vẫn làm được cả hai:
        // guard duy nhất ở đây là thành viên + task chưa lưu trữ, không có ai hỏi workspace còn sống
        // không. Đây là ô trống đắt nhất mà bảng rule × path tìm ra.
        xyz.hustlytasker.tenant.entity.Workspace workspace = reviewAccessGuard.requireActiveWorkspace(asset.getWorkspaceId());
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        return new AssetTaskContext(asset, task, member.getRole());
    }

    /** delegateFlip: CAS status + insert TaskStatusHistory, cùng transaction (#23-24/#39-40). */
    private Task flipStatus(Task task, String targetStatus, String callerUserId, TaskStatusHistory.Source source) {
        int updated = taskRepository.casUpdateStatus(
                task.getId(), targetStatus, task.getDeadline(), task.getIsArchived(),
                task.getProductLink(), task.getVersion());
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
                .createdAt(LocalDateTime.now(clock))
                .build());

        return updatedTask;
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
