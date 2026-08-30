package xyz.hustlytasker.notification.service;

import lombok.Builder;
import xyz.hustlytasker.notification.entity.NotificationType;

/**
 * F12 — tham số của {@code createNotificationInternal(params)} trong class diagram.
 *
 * <p>Là một record chứ không phải một chuỗi tham số dài vì diagram vẽ đúng như vậy, và vì
 * {@link NotificationActionsService#createBulkInternal} dùng lại NGUYÊN khối này cho N người nhận —
 * một chữ ký 7 tham số nhân đôi ở hai method là chỗ hai bên trôi lệch nhau.
 *
 * <p><b>{@code title}/{@code body} là chuỗi ĐÃ render sẵn, không phải khoá i18n.</b> Mọi call site có
 * từ F03 tới F11 đều dựng câu tiếng Việt đầy đủ ngay lúc tạo, và email digest của Giai đoạn C dựa
 * thẳng vào đó ({@code buildTemplateParams} không đọc {@code metadata}) — xem checklist §1.
 */
@Builder
public record CreateNotificationParams(
        String userId,
        NotificationType type,
        String title,
        String body,
        String actorId,
        String taskId,
        String metadata
) {
}
