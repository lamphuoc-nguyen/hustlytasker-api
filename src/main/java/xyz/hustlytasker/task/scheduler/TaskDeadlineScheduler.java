package xyz.hustlytasker.task.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F04 E5 + F12 cụm 1 (msg#4-9) — lượt quét hạn chót hằng giờ.
 *
 * <h2>F12 Giai đoạn C đổi gì ở đây</h2>
 * <ul>
 *   <li><b>Thêm nhánh {@code TASK_DEADLINE_APPROACHING}</b> (msg#4-6) — trước đây chỉ có
 *       {@code TASK_OVERDUE}, tức hệ thống chỉ biết báo khi đã MUỘN.</li>
 *   <li><b>Thêm dedup TƯỜNG MINH cho nhánh mới.</b> Đây là mảnh duy nhất của cụm 1 mà quyết định D1
 *       (bỏ cái vỏ HTTP có bí mật gác cổng — biến {@code CRON_SECRET} đã bị xoá khỏi {@code .env}
 *       ngày 2026-09-02, F16 D1 / {@code OPEN_ITEMS.md} H13) KHÔNG được phép bỏ theo, và lý do rất cụ thể:
 *       {@code TASK_OVERDUE} được gác NGẦM bởi CAS đổi status ({@code IN_PROGRESS → OVERDUE} chỉ chạy
 *       đúng một lần), nhưng "sắp tới hạn" KHÔNG có transition status nào để dựa vào — thiếu
 *       {@code existsByUserIdAndTaskIdAndType}, một task còn 2 tiếng nữa tới hạn sẽ sinh một thông báo
 *       MỚI mỗi giờ, mỗi lượt quét.</li>
 *   <li><b>Cả hai nhánh đi qua {@code NotificationActionsService.createInternal}</b> thay vì
 *       {@code notificationRepository.save} thẳng — đó là thứ nối chúng vào cổng email (msg#7-9), và
 *       hai loại này là hai loại DUY NHẤT trong {@code NotificationBypassConfig} được vượt qua digest
 *       lẫn giờ im lặng (quyết định của user, 2026-08-30).</li>
 * </ul>
 *
 * <p>{@code notificationRepository} vẫn được giữ làm dependency vì nhánh dedup đọc thẳng từ nó —
 * {@code createInternal} chỉ GHI, việc hỏi "đã báo chưa" không thuộc về nó.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskDeadlineScheduler {

    private final TaskRepository taskRepository;
    private final NotificationRepository notificationRepository;
    private final NotificationActionsService notificationActionsService;
    private final WorkspaceRepository workspaceRepository;
    // Spec v2 §14: the overdue flip writes its history row (C3, cron) in the same per-task transaction.
    private final TaskStatusRecorder taskStatusRecorder;
    private final PlatformTransactionManager transactionManager;

    /** Diagram không ghi con số này — xem application.yml cho lý do chọn 24 giờ. */
    @Value("${app.notification.deadline-approaching-hours:24}")
    private int deadlineApproachingHours;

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

        checkApproachingDeadlines(now);
    }

    /**
     * F12 msg#4-6 — cảnh báo "sắp tới hạn".
     *
     * <p>Chạy TRONG cùng method {@code @Scheduled} với lượt quét quá hạn, ngay SAU nó, và thứ tự đó có
     * ý nghĩa: một task vừa bị đánh {@code OVERDUE} ở trên đã rời khỏi {@code IN_PROGRESS}, nên nó
     * không còn lọt vào cửa sổ "sắp tới hạn" nữa và không ai nhận hai lá thư mâu thuẫn trong cùng một
     * phút.
     *
     * <p>Không có CAS nào ở đây vì không có gì để đổi — "sắp tới hạn" không phải một trạng thái của
     * Task, chỉ là một quan sát về thời gian. Vì thế dedup phải tường minh (xem javadoc class).
     */
    private void checkApproachingDeadlines(LocalDateTime now) {
        log.info("[CRON F12] Bắt đầu quét task sắp tới hạn (ngưỡng {} giờ)...", deadlineApproachingHours);
        LocalDateTime threshold = now.plusHours(deadlineApproachingHours);

        // Chỉ IN_PROGRESS: cùng whitelist OVERDUE_ELIGIBLE mà nhánh quá hạn dùng, để không báo cho task
        // đã nộp / đã xong / đang chờ duyệt. `deadline` của những trạng thái đó đã bị null hoá theo
        // TaskStatusCatalog.requiresNullDeadline, nhưng lọc theo status là hàng rào không phụ thuộc
        // vào việc đó vẫn đúng.
        List<Task> approaching = taskRepository.findByStatusAndDeadlineBetween(
                TaskStatusCatalog.IN_PROGRESS, now, threshold);

        int notified = 0;
        for (Task task : approaching) {
            try {
                if (notifyApproachingDeadline(task)) {
                    notified++;
                }
            } catch (Exception e) {
                log.error("[CRON F12] Không báo được hạn chót sắp tới cho task {}", task.getId(), e);
            }
        }
        log.info("[CRON F12] Quét task sắp tới hạn xong: {}/{} task được báo",
                notified, approaching.size());
    }

    private boolean notifyApproachingDeadline(Task task) {
        if (task.getAssigneeId() == null) {
            // Không có người làm thì không có ai để nhắc. Khác nhánh TASK_STARTED/TASK_DELIVERED của
            // F05 A3 (báo cho admin khi không có assignedById): ở đó người nhận là người GIAO việc,
            // còn ở đây người nhận đúng là người PHẢI làm — không có ai thay thế hợp lý.
            return false;
        }
        // msg#5-6 — dedup. Xem javadoc class về vì sao nhánh này không thể dựa vào CAS như TASK_OVERDUE.
        if (notificationRepository.existsByUserIdAndTaskIdAndType(
                task.getAssigneeId(), task.getId(), NotificationType.TASK_DEADLINE_APPROACHING)) {
            return false;
        }

        Workspace workspace = workspaceRepository.findById(task.getWorkspaceId()).orElse(null);
        String workspaceName = workspace != null ? workspace.getName() : "Workspace";

        // msg#7-9 — qua service chứ không save thẳng: đó là thứ nối vào cổng email.
        notificationActionsService.createInternal(CreateNotificationParams.builder()
                .userId(task.getAssigneeId())
                .type(NotificationType.TASK_DEADLINE_APPROACHING)
                .taskId(task.getId())
                .title("Task sắp tới hạn")
                .body("Task: " + task.getTitle() + " của bạn trong workspace " + workspaceName
                        + " sẽ tới hạn lúc " + task.getDeadline())
                .actorId(task.getAssignedById())
                .build());
        return true;
    }

    // KHÔNG đặt @Transactional ở đây (cả trên method này lẫn trên checkOverdueTasks): transaction phải
    // ở mức TỪNG task để 1 row hỏng không rollback cả lượt quét — đúng khuôn WorkspaceHardDeleteScheduler.
    // Spec v2 §14: transaction từng-task đó giờ là một TransactionTemplate bọc CAS + dòng lịch sử (trước đây
    // casUpdateStatus tự mang transaction riêng, nên một dòng lịch sử ghi sau nó sẽ nằm ở transaction khác);
    // method này là private nên @Transactional cũng vô nghĩa, proxy Spring không thấy.
    private void processOverdueTask(Task task) {
        // Kiểm tra whitelist để đảm bảo an toàn, không đè trạng thái của Review module
        if (!TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(task.getStatus())) {
            return;
        }

        TaskStatusChange change = TaskStatusChange.builder()
                .taskId(task.getId())
                .from(task.getStatus())
                .to(TaskStatusCatalog.OVERDUE)
                .trigger(TaskStatusHistory.Trigger.CRON_DEADLINE)
                .switchCode(TaskStatusHistory.SwitchCode.C3)
                .actorType(TaskStatusHistory.ActorType.SYSTEM)
                // R8: một lần hạn chót trôi qua = một sự kiện, dù lượt quét chạy lại bao nhiêu lần.
                .eventKey("deadline:" + task.getDeadline())
                .build();
        boolean updated = Boolean.TRUE.equals(new TransactionTemplate(transactionManager).execute(tx -> {
            // Cập nhật trạng thái bằng CAS (Optimistic Lock)
            int rows = taskRepository.casUpdateStatus(
                    task.getId(),
                    TaskStatusCatalog.OVERDUE,
                    task.getDeadline(),
                    task.getIsArchived(),
                    task.getProductLink(), // không đổi — cron chỉ đánh dấu quá hạn, không đụng bài đã nộp
                    task.getVersion()
            );
            if (rows == 0) {
                // R7: ai đó vừa đổi task giữa lượt đọc và lượt ghi — bỏ qua êm, nhưng có dấu vết.
                taskStatusRecorder.skipped(change, TaskStatusHistory.SkipReason.LOST_OPTIMISTIC_LOCK);
                return false;
            }
            taskStatusRecorder.changed(change);
            return true;
        }));

        if (updated) {
            log.info("[CRON] Task {} successfully marked as OVERDUE", task.getId());

            // Tạo notification báo quá hạn cho editor
            if (task.getAssigneeId() != null) {
                Workspace workspace = workspaceRepository.findById(task.getWorkspaceId()).orElse(null);
                String workspaceName = workspace != null ? workspace.getName() : "Workspace";

                // F12: qua createInternal thay vì notificationRepository.save thẳng — cùng lý do nhánh
                // "sắp tới hạn" ở trên. `taskId` cũng được điền từ đây (trước F12 cột đó chưa được map),
                // nên dedup của lượt sau có thứ để tra.
                notificationActionsService.createInternal(CreateNotificationParams.builder()
                        .userId(task.getAssigneeId())
                        .type(NotificationType.TASK_OVERDUE)
                        .taskId(task.getId())
                        .title("Task quá hạn")
                        .body("Task: " + task.getTitle() + " của bạn trong workspace " + workspaceName + " đã quá hạn")
                        .actorId(task.getAssignedById())
                        .build());
            }
        }
    }
}
