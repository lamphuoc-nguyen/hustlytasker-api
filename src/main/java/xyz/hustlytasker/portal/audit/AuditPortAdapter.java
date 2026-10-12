package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.common.audit.AuditPort;

/**
 * OC D11 (OPEN_ITEMS N23) — adapter DUY NHẤT của {@link AuditPort}, thay cho năm adapter giống hệt nhau
 * ({@code Tenant}/{@code User}/{@code Auth}/{@code Billing}/{@code TaskAuditPortAdapter}). {@code portal} sở hữu bảng
 * {@code AuditLog} nên là nơi duy nhất được nối port này vào {@link AuditLogService}. Không nuốt exception — best-effort
 * là việc của caller (javadoc {@link AuditPort}).
 */
@Component
@RequiredArgsConstructor
public class AuditPortAdapter implements AuditPort {

    private final AuditLogService auditLogService;

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId);
    }

    @Override
    public void record(String workspaceId, String profileId, String actorUserId,
                       String action, String targetType, String targetId,
                       java.util.Map<String, Object> beforeData, java.util.Map<String, Object> afterData) {
        auditLogService.record(workspaceId, profileId, actorUserId, action, targetType, targetId, beforeData, afterData);
    }
}
