package xyz.hustlytasker.portal.event;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import xyz.hustlytasker.notification.entity.NotificationType;

/**
 * F09 D1 (msg#42 {@code notifyProfileAdminsOfRequest}) — cùng lý lẽ với F05's
 * {@code TaskAdminNotificationEvent}: publish rồi xử lý ở {@code @TransactionalEventListener(AFTER_COMMIT)},
 * không ghi {@code Notification} thẳng trong transaction tạo {@code ClientTaskRequest}. Khác ở chỗ đối
 * tượng nhận là OWNER/ADMIN của một PROFILE (đúng nguyên văn "notifyProfileAdminsOfRequest"), không phải
 * của một Workspace — một request của khách có thể liên quan tới bất kỳ Workspace nào trong profile đó.
 */
@Getter
@RequiredArgsConstructor
public class ProfileAdminNotificationEvent {
    private final String profileId;
    private final NotificationType type;
    private final String title;
    private final String body;
}
