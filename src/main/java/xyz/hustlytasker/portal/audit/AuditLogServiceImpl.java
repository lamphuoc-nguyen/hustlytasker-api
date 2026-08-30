package xyz.hustlytasker.portal.audit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class AuditLogServiceImpl implements AuditLogService {

    private final AuditLogRepository auditLogRepository;
    // F05 A9: Clock injectable, không LocalDateTime.now() trần (đúng bài học OPEN_ITEMS N11).
    private final Clock clock;

    @Override
    public void record(String workspaceId, String actorUserId, String action, String targetType, String targetId) {
        auditLogRepository.save(AuditLog.builder()
                .workspaceId(workspaceId)
                .actorUserId(actorUserId)
                .action(action)
                .targetType(targetType)
                .targetId(targetId)
                .createdAt(LocalDateTime.now(clock))
                .build());
    }
}
