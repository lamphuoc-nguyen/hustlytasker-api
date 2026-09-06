package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.tenant.audit.TenantAuditPort;

/**
 * F16 D7 — implementation duy nhất của {@link TenantAuditPort}, phía {@code portal} (module sở hữu
 * bảng {@code AuditLog}). Xem javadoc {@link TenantAuditPort} cho lý do pattern này tồn tại thay vì
 * một cạnh {@code tenant -> portal::audit} thẳng.
 *
 * <p>Không có logic nào ở đây, và đó là đúng: adapter chỉ đổi chiều phụ thuộc, không đổi ngữ nghĩa.
 * Mọi luật ghi audit vẫn nằm ở {@link AuditLogService}.
 */
@Component
@RequiredArgsConstructor
public class TenantAuditPortAdapter implements TenantAuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId);
    }
}
