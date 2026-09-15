package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.audit.TaskAuditPort;

/**
 * AF G (2026-09-14) — implementation duy nhất của {@link TaskAuditPort}, phía {@code portal} (module sở hữu bảng
 * {@code AuditLog}). Cùng khuôn {@link TenantAuditPortAdapter}/{@link UserAuditPortAdapter}: không có logic nào ở đây — adapter chỉ
 * đổi chiều phụ thuộc, mọi luật ghi audit vẫn nằm ở {@link AuditLogService}.
 */
@Component
@RequiredArgsConstructor
public class TaskAuditPortAdapter implements TaskAuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId);
    }
}
