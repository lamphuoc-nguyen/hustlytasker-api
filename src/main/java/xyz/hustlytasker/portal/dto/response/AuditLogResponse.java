package xyz.hustlytasker.portal.dto.response;

import lombok.Builder;

import java.time.LocalDateTime;

/**
 * P7 — một dòng nhật ký trên trang audit.
 *
 * <h2>{@code id} là {@code String}, không phải {@code Long} (msg#18)</h2>
 * Cột là {@code bigint}/sequence — entity duy nhất của dự án không dùng UUID text. Sequence msg#18 vẽ
 * {@code serialize BigInt thành string}, và lý do không nằm ở Java: JavaScript đọc số nguyên quá
 * {@code Number.MAX_SAFE_INTEGER} sẽ LÀM TRÒN, im lặng. Hôm nay id còn nhỏ nên trả số vẫn "chạy" —
 * đó chính là kiểu lỗi chỉ lộ ra sau nhiều năm ghi log, khi không ai còn nhớ vì sao.
 *
 * <h2>{@code createdAt} để {@code LocalDateTime}</h2>
 * msg#18 vẽ {@code Date thành ISO}; Jackson đã serialize {@code LocalDateTime} thành ISO-8601 sẵn, nên
 * đây là "đã đúng", không phải "chưa làm".
 *
 * <h2>Hai trục tenant cùng xuất hiện</h2>
 * Cả {@code workspaceId} lẫn {@code profileId} đều được trả, và cả hai đều có thể {@code null}:
 * {@code workspaceId} null với hành động cấp profile, và null cả với dòng sống sót hard-delete workspace
 * ({@code V12} SET NULL). Người đọc cần thấy sự khác biệt đó chứ không phải một ô trống không giải thích.
 *
 * <h2>{@code beforeData}/{@code afterData} ĐÃ QUA {@code AuditDataRedactor}</h2>
 * Không bao giờ gán thẳng từ entity. Hôm nay chúng luôn {@code null} vì đường ghi chưa nhận hai cột này
 * (quyết định {@code Q-P7-3}) — xem javadoc {@code AuditDataRedactor}.
 */
@Builder
public record AuditLogResponse(
        String id,
        String workspaceId,
        String profileId,
        String action,
        String targetType,
        String targetId,
        AuditActorResponse actor,
        String beforeData,
        String afterData,
        String ipAddress,
        String userAgent,
        LocalDateTime createdAt
) { }
