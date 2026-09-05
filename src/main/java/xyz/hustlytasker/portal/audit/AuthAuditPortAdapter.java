package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.audit.AuthAuditPort;

/**
 * P8 Giai đoạn C — implementation duy nhất của {@link AuthAuditPort}, phía {@code portal} (module sở
 * hữu bảng {@code AuditLog}). Xem javadoc {@link AuthAuditPort} cho lý do pattern này tồn tại thay vì
 * một cạnh {@code auth -> portal::audit} thẳng, và cho hai phương án gọn hơn đã bị bỏ.
 *
 * <p>Không có logic nào ở đây, và đó là đúng: adapter chỉ đổi chiều phụ thuộc, không đổi ngữ nghĩa —
 * y hệt {@link TenantAuditPortAdapter} và {@link UserAuditPortAdapter} ngay cạnh.
 */
@Component
@RequiredArgsConstructor
public class AuthAuditPortAdapter implements AuthAuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId);
    }
}
