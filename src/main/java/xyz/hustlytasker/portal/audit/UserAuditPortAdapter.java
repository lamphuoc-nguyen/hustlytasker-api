package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.user.audit.UserAuditPort;

/**
 * P8 Giai đoạn B — implementation duy nhất của {@link UserAuditPort}, phía {@code portal} (module
 * sở hữu bảng {@code AuditLog}). Xem javadoc {@link UserAuditPort} cho lý do pattern này tồn tại
 * thay vì một cạnh {@code user -> portal::audit} thẳng.
 *
 * <p>Không có logic nào ở đây, và đó là đúng: adapter chỉ đổi chiều phụ thuộc, không đổi ngữ nghĩa
 * — y hệt {@link TenantAuditPortAdapter} ngay cạnh. Mọi luật ghi audit vẫn nằm ở
 * {@link AuditLogService}.
 */
@Component
@RequiredArgsConstructor
public class UserAuditPortAdapter implements UserAuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId);
    }
}
