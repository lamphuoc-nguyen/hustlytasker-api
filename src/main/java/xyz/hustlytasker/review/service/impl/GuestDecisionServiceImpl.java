package xyz.hustlytasker.review.service.impl;

import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.clientchannel.api.ClientRecipientDirectory;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.StaffNoticeText;
import xyz.hustlytasker.review.dto.request.SubmitGuestDecisionRequest;
import xyz.hustlytasker.review.dto.response.GuestDecisionResponse;
import xyz.hustlytasker.review.entity.GuestDecision;
import xyz.hustlytasker.review.entity.GuestSession;
import xyz.hustlytasker.review.entity.ReviewActivity;
import xyz.hustlytasker.review.entity.ReviewAsset;
import xyz.hustlytasker.review.entity.ReviewComment;
import xyz.hustlytasker.review.entity.ReviewPipelineStatus;
import xyz.hustlytasker.review.entity.ReviewState;
import xyz.hustlytasker.review.entity.ReviewVersion;
import xyz.hustlytasker.review.entity.ShareLink;
import xyz.hustlytasker.review.event.ClientDecisionEvent;
import xyz.hustlytasker.review.event.GuestDecisionRecordedEvent;
import xyz.hustlytasker.review.repository.ReviewActivityRepository;
import xyz.hustlytasker.review.repository.ReviewAssetRepository;
import xyz.hustlytasker.review.repository.ReviewCommentRepository;
import xyz.hustlytasker.review.repository.ReviewVersionRepository;
import xyz.hustlytasker.review.service.GuestDecisionService;
import xyz.hustlytasker.review.service.GuestSubscriptionService;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.util.GuestShareVersionResolver;
import xyz.hustlytasker.review.util.GuestWriteContextResolver;
import xyz.hustlytasker.review.util.ReviewStaffNotifier;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusNotices;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * F08 C3-C9. Xem javadoc của {@link GuestDecisionService} cho bốn bất biến của cụm này.
 *
 * <p><b>Thứ tự các lời gọi trong {@link #submit} không được xáo.</b> Mọi câu
 * {@code @Modifying(clearAutomatically = true)} (CAS reviewState, đóng dấu statusId, và cả hai
 * method đồng bộ Task) xoá sạch persistence context — kể cả hàng đợi các {@code persist()} chưa
 * flush. Đó chính là con bug đã tốn hai test của F06 để tìm ra
 * ({@code ReviewPipelineServiceImpl.notifyUploader}): một {@code save()} nằm trước một câu CAS sẽ bị
 * VỨT ĐI trong im lặng, không lỗi, không log. Ở đây mọi lệnh ghi hàng mới đều dùng
 * {@code saveAndFlush} vì lý do đó — đừng "dọn dẹp" chúng về {@code save()}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GuestDecisionServiceImpl implements GuestDecisionService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /**
     * msg#44 {@code REVIEW_STATUS_MAP} + §4 luật 2. Chỉ có MỘT chiều được diagram viết ra:
     * "quyết định trên bản HEAD đặt {@code ReviewAsset.statusId = Hoàn tất}". Chiều ngược lại
     * (khách đổi ý sang request_changes) KHÔNG được diagram nói tới, và bịa ra một chuỗi status thứ
     * hai cho cột này là tự thêm từ vựng cho một cột vốn đã là nợ "string-as-business-logic". Thay
     * vào đó dùng lại {@code clearApprovedStatus} có sẵn từ F06 — nó tồn tại đúng cho ngữ nghĩa
     * "phê duyệt cũ không còn hiệu lực". Xem {@link #applyHeadAssetStatus}.
     */
    private static final String ASSET_APPROVED_STATUS = TaskStatusCatalog.COMPLETED;

    private static final String ACTIVITY_GUEST_APPROVED =
            xyz.hustlytasker.review.util.ReviewActivityTypes.GUEST_DECISION_APPROVED;
    private static final String ACTIVITY_GUEST_CHANGES_REQUESTED =
            xyz.hustlytasker.review.util.ReviewActivityTypes.GUEST_DECISION_CHANGES_REQUESTED;

    private final ReviewVersionRepository versionRepository;
    private final ReviewAssetRepository assetRepository;
    private final ReviewCommentRepository commentRepository;
    private final ReviewActivityRepository activityRepository;
    private final TaskRepository taskRepository;
    private final TaskSyncService taskSyncService;
    // Spec v2 §3/§11/§15: "editor + manager" (the assigner, else every OWNER/ADMIN), written after commit, once each.
    private final TaskManagerResolver taskManagerResolver;
    private final ReviewStaffNotifier staffNotifier;
    private final GuestSubscriptionService guestSubscriptionService;
    // W7: a personal-link session is a contact — its emails follow the contact's settings, never the /r/ PIN subscription.
    private final ClientRecipientDirectory clientRecipientDirectory;
    private final GuestWriteContextResolver guestWriteContextResolver;
    private final GuestShareVersionResolver guestShareVersionResolver;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Override
    @Transactional
    public GuestDecisionResponse submit(String slug,
                                        String unlockToken,
                                        String guestToken,
                                        SubmitGuestDecisionRequest request,
                                        String userAgent) {
        // msg#33-34 (cổng) rồi msg#37-38 (danh tính), đúng thứ tự đó — xem GuestWriteContextResolver.
        GuestWriteContextResolver.GuestWriteContext ctx =
                guestWriteContextResolver.resolve(slug, unlockToken, guestToken, request, userAgent);
        ShareLink share = ctx.share();
        GuestSession guest = ctx.guest();

        // msg#40-42. Không có guard DECISIONS_DISABLED: ShareLink KHÔNG có cột allowDecisions — cả
        // schema (V1__baseline.sql) lẫn class diagram đều xác nhận nó chưa từng tồn tại (§5.6(c)).
        // Người dùng chốt 2026-08-26: coi msg#42 là ước vọng của diagram chưa bao giờ có cột đứng
        // sau, KHÔNG mượn tạm allowComments làm công tắc (làm vậy là gộp hai thứ khác nhau và âm
        // thầm đổi ý nghĩa của những link đã tồn tại).
        GuestShareVersionResolver.ResolvedVersion resolved =
                guestShareVersionResolver.resolve(share, request.getVersionId());
        ReviewVersion version = resolved.version();
        ReviewAsset asset = resolved.asset();
        GuestDecision decision = request.getDecision();

        // msg#43 (§4 luật 1): bản còn DRAFT, hoặc chưa encode xong, chưa phải thứ để duyệt.
        if (version.getPipelineStatus() != ReviewPipelineStatus.READY
                || version.getReviewState() == ReviewState.DRAFT) {
            throw new AppException(ErrorCode.GUEST_DECISION_STATE_INVALID);
        }

        // The task as it was before this decision touched it: the notices name it, and the backup listener must know
        // the status the sync path started from (GuestDecisionRecordedEvent.taskStatus).
        Task task = asset.getTaskId() == null ? null : taskRepository.findById(asset.getTaskId()).orElse(null);
        // Spec v2 §9.3: a decision is taken only while the task is neither cancelled nor archived — the portal refuses the
        // same tasks (PortalDerive.wasSentToClient). Hoàn tất still is (AC17: the note must not be lost). Before any write,
        // so a link left live on a cancelled task can no longer stamp its cut approved.
        if (task != null && (Boolean.TRUE.equals(task.getIsArchived())
                || TaskStatusCatalog.CANCELLED_ANY.contains(task.getStatus()))) {
            throw new AppException(ErrorCode.GUEST_DECISION_STATE_INVALID);
        }

        ReviewState current = version.getReviewState();
        ReviewState target = decision.targetState();
        boolean changed = current != target;

        if (changed && versionRepository.casReviewState(version.getId(), current, target) == 0) {
            // msg#44/#47: CAS trên trạng thái hiện tại. 0 dòng = có người đổi dưới chân. Spec v2 §9.3 (bấm đúp / gửi lại
            // cùng quyết định): nếu kẻ thắng đã đưa bản về ĐÚNG quyết định này (hai tab, hai khách cùng link) thì đây là
            // một no-op — ghi chú vẫn phải được lưu, không phải một lỗi cho khách. Khác quyết định thì vẫn là thua race.
            ReviewState now = versionRepository.findById(version.getId())
                    .map(ReviewVersion::getReviewState).orElse(null);
            if (now != target) {
                throw new AppException(ErrorCode.GUEST_DECISION_RACE_LOST);
            }
            changed = false;
        }

        String taskStatusBefore = task == null ? null : task.getStatus();

        // msg#48 — NGOÀI khối if: ghi chú được lưu trên CẢ hai đường, kể cả no-op (msg#46). Đây là
        // bất biến 1 của javadoc interface; khách gõ một đoạn góp ý rồi bấm lại đúng nút cũ vẫn phải
        // thấy góp ý của mình được ghi nhận.
        ReviewComment note = persistDecisionNote(share, guest, version, request.getNote());

        // msg#49 — NGOÀI khối if, cùng lý lẽ với persistDecisionNote ngay trên: cả hai nhánh đều là
        // một quyết định của khách, và bản thân lời gọi đã tự chống trùng (UNIQUE (email, assetId) +
        // ON CONFLICT DO NOTHING), nên bấm lại lần thứ hai không tạo dòng nào và cũng không phát thêm
        // một lá thư PIN nào.
        //
        // Dòng sinh ra ở đây là PENDING, KHÔNG phải người nhận thư (A12). Nếu ai đó sau này "đơn giản
        // hoá" bằng cách đóng dấu verifiedAt luôn tại đây thì cú bấm duyệt video biến thành sự đồng ý
        // nhận thư mà khách chưa từng bấm — đúng thứ V10 được viết ra để ngăn.
        //
        // W7 fix: never for a session opened through a personal link (/r/i/{token}). That person is a client CONTACT: the
        // agency decides how to reach them (the contact's channels, their email opt-out), and the page never offers them
        // the PIN entry — the PIN email would land in an inbox the agency may have switched email off for, with a code
        // nobody can use.
        if (!clientRecipientDirectory.isPersonalLinkSession(guest.getId())) {
            guestSubscriptionService.subscribeGuestOnDecision(share, asset.getId(), guest);
        }

        if (!changed) {
            AUDIT_LOG.info("event=REVIEW_GUEST_DECISION_NOOP shareLinkId={} guestSessionId={} versionId={} state={}",
                    share.getId(), guest.getId(), version.getId(), current);
            // §9.3 / AC11: the same "Request changes" again on the newest cut WITH a new note is more feedback — the
            // note above is saved, the task follows V5 from wherever it is now (A6 stays; a cut re-sent A7 → A5 opens
            // a new round), and editor + manager hear about it. No note: a double-click — nothing at all.
            if (decision == GuestDecision.REQUEST_CHANGES && resolved.isHead() && task != null && note != null) {
                taskSyncService.syncTaskOnGuestChangesRequested(task.getId(), guest.getId(), asset.getId(),
                        version.getId(), "note:" + note.getId());
                // W5-A: the client's further notes are a decision of their own (AC11) — one event, keyed by the note.
                publishClientDecision(share, guest, version, asset, decision, true, "note:" + note.getId(), note, task);
                notifyStaff(task, guest, version, decision, true);
            }
            return buildResponse(version.getId(), current, false, resolved.isHead());
        }

        // §4 luật 4: MỖI cú lật ghi một dòng. No-op ở trên đã return nên không có dòng nào cho một
        // cú bấm không đổi gì — đó là lý do lời gọi này nằm sau khối return, không trước.
        ReviewActivity activity = recordActivity(share, guest, version, asset, decision);

        if (resolved.isHead()) {
            // opt [isHead] — toàn bộ phần lan ra ngoài nằm trong khối này. Bản cũ dừng ở cú lật
            // reviewState + dòng activity phía trên (§9.3: chỉ quyết định trên bản MỚI NHẤT kéo theo task).
            applyHeadAssetStatus(asset, decision);
            syncTask(asset, version, guest, decision, activity.getId());
        }

        publishDecisionEvent(share, guest, version, asset, decision, target, resolved.isHead(), activity.getId(),
                taskStatusBefore);

        // LAST (after every bulk update — F17-1): the client-message event and the notices are delivered after commit, so a
        // failure there never turns the client's recorded decision into an error (§15).
        if (task != null) {
            publishClientDecision(share, guest, version, asset, decision, resolved.isHead(), activity.getId(), note, task);
        }
        if (resolved.isHead() && task != null) {
            notifyStaff(task, guest, version, decision, false);
        }

        AUDIT_LOG.info("event=REVIEW_GUEST_DECISION shareLinkId={} guestSessionId={} versionId={} from={} to={} head={}",
                share.getId(), guest.getId(), version.getId(), current, target, resolved.isHead());

        return buildResponse(version.getId(), target, true, resolved.isHead());
    }

    // ================================================================================ C5

    /**
     * msg#48 {@code persistDecisionNote}. Ghi chú của khách trở thành một {@code ReviewComment} —
     * KHÔNG phải một cột trên {@code ReviewVersion}: nó là lời của một người, thuộc về cùng dòng thời
     * gian với mọi comment khác, và {@code ReviewComment} đã mang sẵn cả ba cột danh tính khách.
     *
     * <p>{@code isInternal = !allowComments} là câu chữ của chính msg#48 ("public; internal nếu
     * allowComments=false"): link tắt bình luận thì ghi chú vẫn được LƯU, chỉ không hiện lại cho
     * khách — nội bộ vẫn đọc được. Đây là lý do {@code GUEST_COMMENTS_DISABLED} (chặn thẳng ở đường
     * comment) KHÔNG được dùng ở đây.
     *
     * @return the saved note, or null when there was none
     */
    private ReviewComment persistDecisionNote(ShareLink share, GuestSession guest, ReviewVersion version, String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        ReviewComment saved = commentRepository.saveAndFlush(ReviewComment.builder()
                .versionId(version.getId())
                .body(note)
                .internal(!share.isAllowComments())
                .guestSessionId(guest.getId())
                .guestName(guest.getName())
                .shareLinkId(share.getId())
                .build());
        commentRepository.incrementCommentCount(version.getId());
        return saved;
    }

    // ================================================================================ C4

    /**
     * §4 luật 2, nửa {@code ReviewAsset}. Hai chiều KHÔNG đối xứng, và sự bất đối xứng đó là cố ý —
     * xem {@link #ASSET_APPROVED_STATUS}: duyệt thì ĐÓNG DẤU, đổi ý thì GỠ DẤU (dùng lại
     * {@code clearApprovedStatus} của F06), chứ không đóng một con dấu thứ hai.
     */
    private void applyHeadAssetStatus(ReviewAsset asset, GuestDecision decision) {
        if (decision == GuestDecision.APPROVE) {
            assetRepository.applyGuestDecisionStatus(asset.getId(), ASSET_APPROVED_STATUS);
        } else {
            assetRepository.clearApprovedStatus(asset.getId(), ASSET_APPROVED_STATUS);
        }
    }

    // ================================================================================ C6/C7/C8

    /**
     * msg#50-56. Cả hai method của {@link TaskSyncService} đều KHÔNG ném lỗi (xem javadoc của
     * chúng) — thất bại đồng bộ Task không được phép biến một quyết định đã commit thành một 500 với
     * khách. Cái thua ở đây do listener backup C10 nhặt lại.
     *
     * <p><b>Thông báo (msg#52-53/#55-56) KHÔNG nằm trong listener backup.</b> Ranh giới đó là câu trả lời cho A14:
     * listener chạy lại được vì mọi bước của nó là ghi trạng thái có tính bất biến (idempotent) — gửi thông báo thì
     * không, chạy lại là biên tập viên nhận đúp một tin nhắn.
     */
    private void syncTask(ReviewAsset asset, ReviewVersion version, GuestSession guest, GuestDecision decision,
                          String decisionKey) {
        String taskId = asset.getTaskId();
        if (taskId == null) {
            // Asset chưa gắn Task là hợp lệ (F06 cho phép up file không thuộc task nào) — không phải
            // lỗi, chỉ là không có gì để đồng bộ.
            return;
        }
        if (decision == GuestDecision.REQUEST_CHANGES) {
            // §14: the history row names the cut and the (head) version the client asked changes on.
            taskSyncService.syncTaskOnGuestChangesRequested(taskId, guest.getId(), asset.getId(), version.getId(),
                    decisionKey);
        } else {
            taskSyncService.settleTaskOnGuestApproved(taskId, guest.getId(), asset.getId(), version.getId(), decisionKey);
        }
    }

    /**
     * §11 "Khách yêu cầu sửa / Khách duyệt" (11-8 / 11-9): editor ({@code Task.assigneeId}) + manager (§3,
     * {@link TaskManagerResolver}), each once (an assignee who is also the manager gets one — 11-G2), in-app with the task
     * to open — the agency's "client feedback received" row decides (VX-E18). A closed task (AC17) is still announced:
     * the note must not fall on the floor, only the status stays. The approval names the cut and asks the manager to
     * confirm Completed (§9.5: the client's approval never completes a task).
     *
     * <p>{@code actorId = null}: the actor is a CLIENT, not a {@code User.id}, and {@code Notification.actorId} is a FK to
     * users. Written after commit: a failed notice never fails the client's request (11-G3).
     */
    private void notifyStaff(Task task, GuestSession guest, ReviewVersion version, GuestDecision decision,
                             boolean additionalNote) {
        try {
            List<String> recipients = new ArrayList<>();
            if (task.getAssigneeId() != null) {
                recipients.add(task.getAssigneeId());
            }
            recipients.addAll(taskManagerResolver.managersOf(task));

            String cut = StaffNoticeText.version(version.getVersionNumber());
            String taskName = StaffNoticeText.quoted(task.getTitle());
            String client = guest.getName() == null || guest.getName().isBlank() ? "The client" : guest.getName();
            boolean closed = Boolean.TRUE.equals(task.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(task.getStatus());
            // Where V5 took the task (the sync's bulk updates cleared the context — read it again): A5 → A6, Revision (AC12).
            String statusAfter = taskRepository.findById(task.getId()).map(Task::getStatus).orElse(task.getStatus());
            String where = closed ? " The task is closed, so its status and pay stay as they are."
                    : !java.util.Objects.equals(task.getStatus(), statusAfter)
                    ? " The task moved to " + TaskStatusNotices.staffLabel(statusAfter) + "."
                    : "";
            NotificationType type;
            String title;
            String body;
            if (decision == GuestDecision.APPROVE) {
                type = NotificationType.VIDEO_REVIEW_APPROVED;
                title = "The client approved " + cut;
                // §9.5 / 11-9: the approval never completes the task — the manager confirms Completed.
                body = client + " approved " + cut + " of " + taskName + "."
                        + (closed ? "" : " Open the task to mark it Completed.");
            } else if (additionalNote) {
                // AC11: the same request again on the newest cut, with a new note — more feedback, still announced.
                type = NotificationType.VIDEO_CHANGES_REQUESTED;
                title = "The client added notes to " + cut;
                body = client + " sent more change requests for " + cut + " of " + taskName + "." + where;
            } else {
                type = NotificationType.VIDEO_CHANGES_REQUESTED;
                title = "The client requested changes to " + cut;
                body = client + " requested changes to " + cut + " of " + taskName + "." + where;
            }
            staffNotifier.send(ReviewStaffNotifier.without(recipients, null).stream()
                    .map(userId -> ReviewStaffNotifier.Notice.builder()
                            .userId(userId)
                            .type(type)
                            .title(title)
                            .body(body)
                            .taskId(task.getId())
                            .actorId(null)
                            .matrixEvent(AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED)
                            .profileId(task.getProfileId())
                            .build())
                    .toList());
        } catch (Exception e) {
            // Only reads and an in-memory publish happen here; still, never let a notice fail the client's decision.
            log.error("F08 C8: không gửi được thông báo cho taskId={}", task.getId(), e);
        }
    }

    /**
     * W5-A — the client-relevant moment (§11 client column, W5-D): one {@link ClientDecisionEvent} per decision, after the
     * task followed it (the status is read again: the sync's bulk updates cleared the persistence context). Never fails
     * the decision: a problem here is logged.
     */
    private void publishClientDecision(ShareLink share, GuestSession guest, ReviewVersion version, ReviewAsset asset,
                                       GuestDecision decision, boolean head, String eventKey, ReviewComment note,
                                       Task taskBefore) {
        try {
            Task after = taskRepository.findById(taskBefore.getId()).orElse(taskBefore);
            boolean closed = Boolean.TRUE.equals(after.getIsArchived()) || TaskStatusCatalog.TERMINAL.contains(after.getStatus());
            eventPublisher.publishEvent(new ClientDecisionEvent(
                    share.getWorkspaceId(),
                    taskBefore.getId(),
                    asset.getId(),
                    version.getId(),
                    version.getVersionNumber(),
                    decision == GuestDecision.APPROVE
                            ? ClientDecisionEvent.Decision.APPROVED : ClientDecisionEvent.Decision.CHANGES_REQUESTED,
                    ClientDecisionEvent.Source.REVIEW_LINK,
                    List.of(new ClientDecisionEvent.Client(guest.getId(), guest.getName(), guest.getEmail())),
                    share.getId(),
                    note == null ? null : note.getId(),
                    eventKey,
                    head,
                    taskBefore.getStatus(),
                    after.getStatus(),
                    closed,
                    clock.instant()));
        } catch (RuntimeException e) {
            log.error("W5-A: could not publish the client decision of taskId={}", taskBefore.getId(), e);
        }
    }

    // ================================================================================ C9

    /**
     * msg#57-58. Sự kiện DURABLE của Modulith được ghi vào {@code event_publication} trong CÙNG
     * transaction này — nghĩa là quyết định và bản sao lưu của nó cùng sống hoặc cùng chết, không có
     * cửa sổ "đã gửi đi rồi mà quyết định thì rollback".
     *
     * <p>{@code try/catch} là msg#58 nguyên văn: phát sự kiện hỏng thì GHI LOG và khách vẫn nhận
     * 200, vì cú lật đã nằm trong transaction đang sắp commit. Đánh đổi phải nói rõ: mất sự kiện
     * nghĩa là mất luôn bản sao lưu C10 cho lần quyết định này — đường đồng bộ đã chạy ở trên vẫn là
     * đường chính, và nó đã chạy trước khi tới đây.
     */
    private void publishDecisionEvent(ShareLink share,
                                      GuestSession guest,
                                      ReviewVersion version,
                                      ReviewAsset asset,
                                      GuestDecision decision,
                                      ReviewState decidedState,
                                      boolean head,
                                      String decisionKey,
                                      String taskStatusBefore) {
        try {
            eventPublisher.publishEvent(new GuestDecisionRecordedEvent(
                    share.getWorkspaceId(),
                    share.getId(),
                    asset.getId(),
                    version.getId(),
                    asset.getTaskId(),
                    guest.getId(),
                    decision,
                    decidedState,
                    head,
                    decisionKey,
                    taskStatusBefore));
        } catch (Exception e) {
            AUDIT_LOG.info("event=share.decision.event_send_failed shareLinkId={} versionId={}",
                    share.getId(), version.getId());
            log.error("F08 C9: không phát được GuestDecisionRecordedEvent cho versionId={}", version.getId(), e);
        }
    }

    // ================================================================================ Chung

    private ReviewActivity recordActivity(ShareLink share,
                                          GuestSession guest,
                                          ReviewVersion version,
                                          ReviewAsset asset,
                                          GuestDecision decision) {
        // ReviewActivity.type là text tự do và recon A15 (query 6) trả về BẢNG RỖNG — không có từ
        // vựng di sản nào để bám theo, nên hai chuỗi này là mới. Đặt theo khuôn "TASK_SENT_TO_CLIENT"
        // mà F07 đã ghi vào cùng cột, không theo khuôn "task.client_approved" của bản Inngest cũ
        // (chuỗi đó thuộc feed của TaskComment, một bảng chưa có entity Java nào — xem checklist C10).
        // Spec v2: its id is the decision's identity (R8 key of the task-history skip rows).
        return activityRepository.saveAndFlush(ReviewActivity.builder()
                .type(decision == GuestDecision.APPROVE
                        ? ACTIVITY_GUEST_APPROVED
                        : ACTIVITY_GUEST_CHANGES_REQUESTED)
                .workspaceId(share.getWorkspaceId())
                .taskId(asset.getTaskId())
                .assetId(asset.getId())
                .versionId(version.getId())
                .shareLinkId(share.getId())
                .guestSessionId(guest.getId())
                .guestName(guest.getName())
                .createdAt(LocalDateTime.now(clock))
                .build());
    }

    private static GuestDecisionResponse buildResponse(String versionId, ReviewState state, boolean changed, boolean head) {
        return GuestDecisionResponse.builder()
                .versionId(versionId)
                .reviewState(state)
                .changed(changed)
                .head(head)
                .message(state == ReviewState.APPROVED ? "Đã duyệt" : "Đã gửi yêu cầu chỉnh sửa")
                .build();
    }
}
