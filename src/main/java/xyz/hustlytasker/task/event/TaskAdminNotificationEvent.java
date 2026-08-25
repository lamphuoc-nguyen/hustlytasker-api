package xyz.hustlytasker.task.event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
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
 */
@Getter
@RequiredArgsConstructor
public class TaskAdminNotificationEvent {
    private final String workspaceId;
    private final NotificationType type;
    private final String title;
    private final String body;
    /** Người gây ra thay đổi — cũng là người DUY NHẤT bị loại khỏi danh sách nhận. */
    private final String actorId;
}
