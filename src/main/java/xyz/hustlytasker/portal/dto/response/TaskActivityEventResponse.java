package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;
import xyz.hustlytasker.portal.entity.AuditLog;

import java.time.LocalDateTime;

/**
 * F11 msg#7's {@code auditLog(EVENT_LABELS)} — một dòng sự kiện hệ thống (giao việc, đổi trạng thái, ...)
 * interleave cùng bình luận trên {@code getTaskActivityFeed}. Không dựng nhãn tiếng Việt ở đây: diagram chỉ
 * ghi tên biến {@code EVENT_LABELS} chứ không vẽ ra bảng ánh xạ, nên việc {@code action} (chuỗi thô, ví dụ
 * {@code "task.assigned"}) dịch thành nhãn hiển thị nào là việc của tầng service khi build (Giai đoạn C),
 * không đoán trước ở DTO.
 *
 * <p>Luôn rỗng cho tới khi có code thật ghi vào {@code AuditLog} — xem javadoc {@link AuditLog} và F11
 * checklist §1 A1.
 */
@Builder
public record TaskActivityEventResponse(
        Long id,
        String action,
        String actorUserId,
        LocalDateTime createdAt
) {
    public static TaskActivityEventResponse fromEntity(AuditLog log) {
        return TaskActivityEventResponse.builder()
                .id(log.getId())
                .action(log.getAction())
                .actorUserId(log.getActorUserId())
                .createdAt(log.getCreatedAt())
                .build();
    }
}
