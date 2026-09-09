package xyz.hustlytasker.billing.gateway;

import java.time.LocalDateTime;

/**
 * Phần tối thiểu của một webhook mà tầng ghi sổ cần: {@code id} (khoá idempotency — id sự kiện do CỔNG cấp,
 * không phải ta sinh), {@code type} (để dispatch), {@code occurredAt} (thời điểm bên cổng, để §4 phân xử
 * webhook đến muộn/lộn thứ tự — ví dụ {@code subscription.canceled} tới trước {@code subscription.updated}).
 * Body nguyên văn nằm ở {@code WebhookEvent.payload}; handler đọc lại từ đó, không từ record này.
 */
public record GatewayEvent(String id, String type, LocalDateTime occurredAt) {
}
