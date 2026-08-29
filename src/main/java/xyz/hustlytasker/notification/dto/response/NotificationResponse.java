package xyz.hustlytasker.notification.dto.response;

import lombok.Builder;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationType;

import java.time.LocalDateTime;

/**
 * F12 — một dòng trong panel chuông (msg#37).
 *
 * <p><b>CỐ Ý KHÔNG trả về:</b> {@code emailSentAt}/{@code pushSentAt} (sổ sách giao nhận nội bộ — người dùng
 * không hỏi "email này đã gửi chưa", và để lộ nó biến endpoint đọc thành cách dò xem cổng email đang gác ai),
 * {@code metadata} (chưa có người đọc trong pha này, xem javadoc {@link Notification} — trả ra một khối jsonb
 * thô là hứa một hợp đồng chưa ai định nghĩa), và {@code userId} (luôn là chính người gọi; trả lại chỉ tạo ra
 * một field mà client có thể tưởng là lọc được theo).
 *
 * <p>{@code taskId} thì CÓ trả — panel cần nó để bấm vào là mở đúng task.
 */
@Builder
public record NotificationResponse(
        String id,
        NotificationType type,
        String title,
        String body,
        String actorId,
        String taskId,
        boolean isRead,
        boolean isArchived,
        LocalDateTime createdAt
) {
    public static NotificationResponse fromEntity(Notification n) {
        return NotificationResponse.builder()
                .id(n.getId())
                .type(n.getType())
                .title(n.getTitle())
                .body(n.getBody())
                .actorId(n.getActorId())
                .taskId(n.getTaskId())
                .isRead(n.isRead())
                .isArchived(n.isArchived())
                .createdAt(n.getCreatedAt())
                .build();
    }
}
