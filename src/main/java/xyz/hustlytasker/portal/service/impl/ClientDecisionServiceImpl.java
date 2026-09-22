package xyz.hustlytasker.portal.service.impl;

import xyz.hustlytasker.notification.service.AgencyNotificationChannel;
import xyz.hustlytasker.notification.service.AgencyNotificationDefaults;
import xyz.hustlytasker.notification.service.AgencyNotificationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.portal.service.ClientDecisionService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalDerive;
import xyz.hustlytasker.portal.util.PortalScopedTaskResolver;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAdminNotifier;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

/**
 * F09 C2/C3. Xem javadoc {@link ClientDecisionService} cho bốn bất biến của cụm.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientDecisionServiceImpl implements ClientDecisionService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final AgencyNotificationDefaults agencyNotificationDefaults;
    private final PortalScopedTaskResolver taskResolver;
    private final TaskRepository taskRepository;
    private final NotificationRepository notificationRepository;
    private final TaskAdminNotifier taskAdminNotifier;

    @Override
    @Transactional
    public void approveDeliverable(ShareLinkScope scope, String taskId) {
        requireCanApprove(scope);
        Task task = taskResolver.resolve(scope, taskId);
        assertEligibleForDecision(task);

        int updated = taskRepository.casApproveByClient(
                task.getId(),
                TaskStatusCatalog.COMPLETED,
                PortalDerive.CLIENT_REVIEW_APPROVED,
                task.getVersion(),
                TaskStatusCatalog.REVIEW_A5);
        if (updated == 0) {
            // msg#22 — ai đó vừa đổi dưới chân (admin huỷ / bản dựng mới đè). KHÔNG phải lỗi của khách.
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        notifyStaff(task, true);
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
        // "qua cùng các gate như approve" — nguyên văn msg#27 alt, không phải một cặp gate song song.
        assertEligibleForDecision(task);

        int updated = taskRepository.casRequestChangesByClient(
                task.getId(),
                TaskStatusCatalog.REVISION,
                PortalDerive.CLIENT_REVIEW_CHANGES,
                feedback,
                task.getVersion(),
                TaskStatusCatalog.REVIEW_A5);
        if (updated == 0) {
            throw new AppException(ErrorCode.TASK_VERSION_CONFLICT);
        }

        notifyStaff(task, false);
        AUDIT_LOG.info("event=PORTAL_TASK_CLIENT_CHANGES_REQUESTED taskId={} shareLinkId={} clientId={}",
                task.getId(), scope.shareLinkId(), scope.rootClientId());
    }

    /** {@code ClientShareLink.canApprove=false} đóng CẢ HAI cụm — cùng lỗi uniform với token hỏng. */
    private void requireCanApprove(ShareLinkScope scope) {
        if (!scope.canApprove()) {
            throw new AppException(ErrorCode.PORTAL_LINK_UNAVAILABLE);
        }
    }

    /**
     * msg#19 rồi msg#20, ĐÚNG thứ tự đó (§0.2(2)) — dùng chung cho cả approve và requestChanges vì
     * cluster 3 tự khai "qua cùng các gate như approve".
     */
    private void assertEligibleForDecision(Task task) {
        if (TaskStatusCatalog.COMPLETED.equals(task.getStatus())
                || PortalDerive.CLIENT_REVIEW_APPROVED.equals(task.getClientReview())) {
            throw new AppException(ErrorCode.PORTAL_TASK_ALREADY_APPROVED);
        }
        if (!PortalDerive.isClientFacingPhase(task.getStatus())) {
            throw new AppException(ErrorCode.PORTAL_TASK_NOT_AWAITING_REVIEW);
        }
    }

    /**
     * msg#23/#31 "notifyStaff assignee + assignedBy" — nguyên văn diagram nêu ĐÍCH DANH hai người,
     * không phải toàn bộ roster ADMIN/OWNER. {@code assignedById} có thể null (task tự claim từ phiên
     * chợ, F05 A3) — khi đó dùng lại fallback ĐÃ CÓ SẴN của {@link TaskAdminNotifier} (cùng khuôn F04-7/
     * F05 A3: không ai "giao" thì báo cho mọi ADMIN/OWNER thay vì im lặng bỏ qua), không phải hành vi
     * mới bịa ra cho F09.
     *
     * <p>{@code actorId = null}: người gây ra thay đổi là một KHÁCH ẩn danh, không phải {@code User.id}.
     * Best-effort try/catch: lỗi thông báo không được kéo đổ một quyết định đã ghi thành công.
     */
    private void notifyStaff(Task task, boolean approved) {
        String title = approved ? "Khách đã duyệt qua portal" : "Khách yêu cầu chỉnh sửa qua portal";
        String body = approved
                ? "Khách hàng đã duyệt \"" + task.getTitle() + "\"."
                : "Khách hàng yêu cầu chỉnh sửa \"" + task.getTitle() + "\".";
        // VX-E18: "Client feedback received" (in-app) — unless the agency switched it off.
        if (!agencyNotificationDefaults.allows(task.getProfileId(),
                AgencyNotificationEvent.CLIENT_FEEDBACK_RECEIVED, AgencyNotificationChannel.IN_APP)) {
            return;
        }

        try {
            if (task.getAssigneeId() != null) {
                notificationRepository.saveAndFlush(Notification.builder()
                        .userId(task.getAssigneeId())
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .title(title)
                        .body(body)
                        .actorId(null)
                        .build());
            }
            if (task.getAssignedById() != null) {
                notificationRepository.saveAndFlush(Notification.builder()
                        .userId(task.getAssignedById())
                        .type(NotificationType.TASK_STATUS_CHANGED)
                        .title(title)
                        .body(body)
                        .actorId(null)
                        .build());
            } else {
                taskAdminNotifier.notifyAdmins(task.getWorkspaceId(), NotificationType.TASK_STATUS_CHANGED,
                        title, body, null);
            }
        } catch (Exception e) {
            log.error("F09 C2/C3: không gửi được thông báo cho taskId={}", task.getId(), e);
        }
    }
}
