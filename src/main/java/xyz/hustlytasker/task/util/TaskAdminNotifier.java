package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.service.StaffNotice;
import xyz.hustlytasker.notification.service.StaffNotifier;
import xyz.hustlytasker.task.entity.Task;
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
// thay vì im lặng bỏ qua. Dùng ở TaskMarketplaceServiceImpl (F05: claim/return).
//
// Status automation v2 W5-A: the rows themselves go through the ONE staff-notice path (StaffNotifier) — one row per admin
// (11-G2), never the actor (11-G1), each in its own transaction after commit (11-G3), with the task to open when the caller
// names it.
//
// QA VQ-16 ([ADD-11]): a notice about ONE task (claim/return on the marketplace) goes to that task's manager through
// TaskManagerResolver — the Manager picked at creation first — instead of every admin. A task without a picked Manager and
// without an assigner (the claim/return CAS clear assignedById) still reaches every active OWNER/ADMIN, as A3 decided.
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskAdminNotifier {

    private static final Set<WorkspaceRole> ADMIN_ROLES = Set.of(WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final StaffNotifier staffNotifier;
    private final ApplicationEventPublisher eventPublisher;
    private final TaskManagerResolver taskManagerResolver;

    /** Without a task to open (kept for callers that have none). */
    public void notifyAdmins(String workspaceId, NotificationType type, String title, String body, String actorId) {
        notifyAdmins(workspaceId, null, type, title, body, actorId);
    }

    /**
     * Publishes only: the admins are read and the rows written after the business transaction commits
     * ({@link #onTaskAdminNotification}), so this call has no way to break the main action and needs no try/catch.
     */
    public void notifyAdmins(String workspaceId, String taskId, NotificationType type, String title, String body,
                             String actorId) {
        eventPublisher.publishEvent(new TaskAdminNotificationEvent(workspaceId, type, title, body, actorId, taskId));
    }

    /**
     * QA VQ-16 — a notice about {@code task} for "the manager" of it ({@link TaskManagerResolver}, read after commit from
     * the ids the task carries now). Publishes only, like {@link #notifyAdmins}.
     */
    public void notifyManagers(Task task, NotificationType type, String title, String body, String actorId) {
        eventPublisher.publishEvent(new TaskAdminNotificationEvent(task.getWorkspaceId(), type, title, body, actorId,
                task.getId(), true, task.getManagerId(), task.getAssignedById()));
    }

    /**
     * AFTER_COMMIT: only once the main action is real. REQUIRES_NEW because the original transaction is finished; the
     * rows are written when THIS one commits, by {@link StaffNotifier} (each admin on their own).
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onTaskAdminNotification(TaskAdminNotificationEvent event) {
        try {
            // Lọc role NGAY TRONG query: claim là đường đua nóng nhất của F05 (60 lần/giờ/user) — tập cần lấy luôn chỉ là
            // OWNER/ADMIN, không kéo cả roster về Java.
            List<String> recipients = event.isToManagers()
                    ? taskManagerResolver.managersOf(event.getWorkspaceId(), event.getManagerId(), event.getAssignedById())
                    : workspaceMemberRepository.findByWorkspaceIdAndRoleIn(event.getWorkspaceId(), ADMIN_ROLES).stream()
                            .map(WorkspaceMember::getUserId)
                            .toList();
            staffNotifier.send(recipients.stream()
                    .map(userId -> StaffNotice.builder()
                            .userId(userId)
                            .type(event.getType())
                            .title(event.getTitle())
                            .body(event.getBody())
                            .taskId(event.getTaskId())
                            // An ADMIN who claims a task on the market is not told about their own claim (11-G1).
                            .actorId(event.getActorId())
                            .build())
                    .toList());
        } catch (Exception e) {
            log.error("Failed to notify admins of workspace {} (type={})", event.getWorkspaceId(), event.getType(), e);
        }
    }
}
