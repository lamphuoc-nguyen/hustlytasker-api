package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.event.TaskAdminNotificationEvent;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.util.List;
import java.util.Set;

// F05 A3: task tự claim từ phiên chợ không có assignedById (không ai "giao" cả — chính lý do F04-7
// đã từng xảy ra: sendDeliveryOrStartEvents gate cả 2 nhánh TASK_STARTED/TASK_DELIVERED trên
// assignedById != null và dùng chính nó làm người nhận, nên assignedById=null làm câm lặng vĩnh viễn
// 2 loại notification đó). A3 chốt: không có assignedById thì báo cho MỌI ADMIN/OWNER của workspace
// thay vì im lặng bỏ qua. Dùng chung ở TaskServiceImpl (D1 F04: bắt đầu/nộp bài) và
// TaskMarketplaceServiceImpl (F05: claim/return) — 1 chỗ, không chép lại vòng lặp này lần 2.
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskAdminNotifier {

    private static final Set<WorkspaceRole> ADMIN_ROLES = Set.of(WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final NotificationRepository notificationRepository;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Chữ ký giữ nguyên cho mọi call site — chỉ thân method đổi: publish event thay vì ghi thẳng.
     * Việc ghi thật nằm ở {@link #onTaskAdminNotification} chạy SAU khi transaction nghiệp vụ commit.
     * Lời gọi này không còn đường nào làm hỏng việc chính, nên call site không cần try/catch nữa.
     */
    public void notifyAdmins(String workspaceId, NotificationType type, String title, String body, String actorId) {
        eventPublisher.publishEvent(new TaskAdminNotificationEvent(workspaceId, type, title, body, actorId));
    }

    /**
     * AFTER_COMMIT: chỉ gửi khi việc chính đã commit thật. REQUIRES_NEW vì tới thời điểm này transaction
     * gốc đã đóng — không có transaction nào để join. try/catch ở đây MỚI thật sự cô lập được lỗi (ở
     * call site cũ thì không: save() ném ra là transaction gốc đã rollback-only, nuốt exception xong
     * vẫn chết lúc commit bằng UnexpectedRollbackException).
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTaskAdminNotification(TaskAdminNotificationEvent event) {
        try {
            // Lọc role NGAY TRONG query: claim là đường đua nóng nhất của F05 (60 lần/giờ/user) và bản
            // cũ kéo TOÀN BỘ roster của workspace về rồi mới filter trong Java — workspace càng đông
            // thành viên càng đắt, trong khi tập cần lấy luôn chỉ là OWNER/ADMIN.
            List<WorkspaceMember> recipients = workspaceMemberRepository
                    .findByWorkspaceIdAndRoleIn(event.getWorkspaceId(), ADMIN_ROLES);

            List<Notification> notifications = recipients.stream()
                    // Người tự gây ra thay đổi không cần được báo về chính việc mình vừa làm. Trước đây
                    // một ADMIN tự claim task trên phiên chợ sẽ nhận thông báo "task được nhận" của
                    // chính mình — actorId vốn đã có sẵn ở đây, chỉ là chưa ai dùng để loại trừ.
                    .filter(m -> !m.getUserId().equals(event.getActorId()))
                    .map(m -> Notification.builder()
                            .userId(m.getUserId())
                            .type(event.getType())
                            .title(event.getTitle())
                            .body(event.getBody())
                            .actorId(event.getActorId())
                            .build())
                    .toList();

            if (!notifications.isEmpty()) {
                notificationRepository.saveAll(notifications);
            }
        } catch (Exception e) {
            log.error("Failed to notify admins of workspace {} (type={})", event.getWorkspaceId(), event.getType(), e);
        }
    }
}
