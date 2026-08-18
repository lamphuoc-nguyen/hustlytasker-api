package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDeadlineScheduler {

    private final TaskRepository taskRepository;
    private final NotificationRepository notificationRepository;
    private final WorkspaceRepository workspaceRepository;

    @Scheduled(cron = "0 0 * * * ?") // Quét mỗi giờ vào phút thứ 00. (Có thể sửa thành "0 * * * * ?" để quét mỗi phút khi test)
    public void checkOverdueTasks() {
        log.info("[CRON] Starting check for overdue tasks...");
        LocalDateTime now = LocalDateTime.now();

        // Quét các task "Đang thực hiện" đã quá hạn
        List<Task> potentialOverdueTasks = taskRepository.findByStatusAndDeadlineBefore(
                TaskStatusCatalog.IN_PROGRESS, now
        );

        for (Task task : potentialOverdueTasks) {
            try {
                processOverdueTask(task);
            } catch (Exception e) {
                log.error("[CRON] Failed to mark task {} as overdue: {}", task.getId(), e.getMessage());
            }
        }
        log.info("[CRON] Overdue task check completed.");
    }

    // KHÔNG đặt @Transactional ở đây (cả trên method này lẫn trên checkOverdueTasks): transaction phải
    // ở mức TỪNG task để 1 row hỏng không rollback cả lượt quét — đúng khuôn WorkspaceHardDeleteScheduler.
    // Transaction đó do chính TaskRepository.casUpdateStatus mang theo (@Transactional trên query
    // @Modifying); method này lại là private nên có annotate cũng vô nghĩa, proxy Spring không thấy.
    private void processOverdueTask(Task task) {
        // Kiểm tra whitelist để đảm bảo an toàn, không đè trạng thái của Review module
        if (!TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(task.getStatus())) {
            return;
        }

        // Cập nhật trạng thái bằng CAS (Optimistic Lock)
        int updated = taskRepository.casUpdateStatus(
                task.getId(),
                TaskStatusCatalog.OVERDUE,
                task.getDeadline(),
                task.getIsArchived(),
                task.getProductLink(), // không đổi — cron chỉ đánh dấu quá hạn, không đụng bài đã nộp
                task.getVersion()
        );

        if (updated > 0) {
            log.info("[CRON] Task {} successfully marked as OVERDUE", task.getId());

            // Tạo notification báo quá hạn cho editor
            if (task.getAssigneeId() != null) {
                Workspace workspace = workspaceRepository.findById(task.getWorkspaceId()).orElse(null);
                String workspaceName = workspace != null ? workspace.getName() : "Workspace";

                notificationRepository.save(Notification.builder()
                        .userId(task.getAssigneeId())
                        .type(NotificationType.TASK_OVERDUE)
                        .title("Task quá hạn")
                        .body("Task: " + task.getTitle() + " của bạn trong workspace " + workspaceName + " đã quá hạn")
                        .actorId(task.getAssignedById())
                        .build());
            }
        }
    }
}