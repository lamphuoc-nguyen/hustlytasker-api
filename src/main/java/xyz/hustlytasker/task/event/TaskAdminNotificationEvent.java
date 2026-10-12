package xyz.hustlytasker.task.event;

import lombok.Getter;
import xyz.hustlytasker.notification.entity.NotificationType;

/**
 * F05 (review 2026-08-21): "báo cho mọi ADMIN/OWNER của workspace" tách khỏi transaction nghiệp vụ.
 *
 * <p>Trước đây {@code TaskAdminNotifier} ghi {@code Notification} thẳng trong transaction của
 * claim/return/đổi-status, bọc {@code try/catch} để "một lỗi thông báo không được làm hỏng việc chính".
 * Cái bọc đó không làm được điều nó hứa: {@code notificationRepository.save(...)} ném ra là transaction
 * đã bị đánh dấu rollback-only rồi, nên nuốt exception xong vẫn chết ở lúc commit bằng
 * {@code UnexpectedRollbackException} — task claim thành công vẫn trả 500 cho người dùng.
 *
 * <p>Event này để {@code @TransactionalEventListener(AFTER_COMMIT)} xử lý: thông báo chỉ gửi khi việc
 * chính đã commit thật (không có thông báo "đã nhận task" cho một claim bị rollback), và lỗi gửi
 * thông báo nằm ở transaction khác nên không còn đường nào chạm tới việc chính nữa.
 *
 * <p>W5-A: {@code taskId} (last, nullable — an event stored before it reads null): the task the notice opens.
 *
 * <p>QA VQ-16: {@code toManagers} — the notice is about one task and goes to "the manager" of that task
 * ({@code TaskManagerResolver}: the picked {@code managerId}, then {@code assignedById}, while still an active member, else
 * every active OWNER/ADMIN), resolved after commit like the admins. False (an event stored before it reads false): every
 * OWNER/ADMIN, as before.
 */
@Getter
public class TaskAdminNotificationEvent {
    private final String workspaceId;
    private final NotificationType type;
    private final String title;
    private final String body;
    /** Người gây ra thay đổi — cũng là người DUY NHẤT bị loại khỏi danh sách nhận. */
    private final String actorId;
    private final String taskId;
    private final boolean toManagers;
    private final String managerId;
    private final String assignedById;

    public TaskAdminNotificationEvent(String workspaceId, NotificationType type, String title, String body,
                                      String actorId, String taskId, boolean toManagers, String managerId,
                                      String assignedById) {
        this.workspaceId = workspaceId;
        this.type = type;
        this.title = title;
        this.body = body;
        this.actorId = actorId;
        this.taskId = taskId;
        this.toManagers = toManagers;
        this.managerId = managerId;
        this.assignedById = assignedById;
    }

    /** Every OWNER/ADMIN of the workspace, with the task to open. */
    public TaskAdminNotificationEvent(String workspaceId, NotificationType type, String title, String body,
                                      String actorId, String taskId) {
        this(workspaceId, type, title, body, actorId, taskId, false, null, null);
    }

    public TaskAdminNotificationEvent(String workspaceId, NotificationType type, String title, String body,
                                      String actorId) {
        this(workspaceId, type, title, body, actorId, null);
    }
}
