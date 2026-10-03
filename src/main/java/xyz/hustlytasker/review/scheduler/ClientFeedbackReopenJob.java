package xyz.hustlytasker.review.scheduler;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.review.service.impl.TaskSyncServiceImpl;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * VX-E06 "reopen after client feedback". A client who comments on a cut sent to them (without pressing request-changes)
 * reopens the task for changes once their comments have gone quiet for {@link TaskSyncServiceImpl#REOPEN_DELAY}, so a
 * burst of related notes lands as one round instead of one reopen per note.
 *
 * <p>Found by one query each minute: tasks at A5, client still deciding ({@code clientReview=AWAITING}), in a workspace
 * with the rule on, with a client comment on one of their cuts since the task was last sent, and none newer than the
 * delay. Each is then moved on its own ({@link TaskSyncService#reopenAfterClientFeedback}, CAS on the status), so a task
 * someone moved meanwhile is left alone. Same single-instance, idempotent-job assumption as the other janitors (F16 D2).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ClientFeedbackReopenJob {

    static final String DUE_SQL = """
            SELECT t.id AS task_id, t."workspaceId" AS workspace_id
              FROM "Task" t
              JOIN "WorkspaceSettings" s ON s."workspaceId" = t."workspaceId" AND s."reopenAfterClientFeedback"
             WHERE t.status = :sent
               AND t."isArchived" = false
               AND t."clientReview" = 'AWAITING'
               AND EXISTS (
                   SELECT 1 FROM "ReviewComment" c
                     JOIN "ReviewVersion" v ON v.id = c."versionId"
                     JOIN "ReviewAsset" a ON a.id = v."assetId"
                    WHERE a."taskId" = t.id AND a."workspaceId" = t."workspaceId"
                      AND c."isInternal" = false AND c."guestSessionId" IS NOT NULL AND c."deletedAt" IS NULL
                      AND c."createdAt" > (SELECT max(h."createdAt") FROM "TaskStatusHistory" h
                                            WHERE h."taskId" = t.id AND h."toStatus" = :sent
                                              AND h.outcome = 'CHANGED'))
               AND NOT EXISTS (
                   SELECT 1 FROM "ReviewComment" c
                     JOIN "ReviewVersion" v ON v.id = c."versionId"
                     JOIN "ReviewAsset" a ON a.id = v."assetId"
                    WHERE a."taskId" = t.id AND a."workspaceId" = t."workspaceId"
                      AND c."isInternal" = false AND c."guestSessionId" IS NOT NULL AND c."deletedAt" IS NULL
                      AND c."createdAt" > :quietSince)
             LIMIT 200
            """;

    private final NamedParameterJdbcTemplate jdbc;
    private final TaskSyncService taskSyncService;
    private final Clock clock;

    @Scheduled(cron = "0 * * * * *")
    public void reopenQuietFeedback() {
        List<String[]> due = jdbc.query(DUE_SQL, new MapSqlParameterSource()
                        .addValue("sent", TaskStatusCatalog.REVIEW_A5)
                        .addValue("quietSince", LocalDateTime.now(clock).minus(TaskSyncServiceImpl.REOPEN_DELAY)),
                (rs, i) -> new String[]{rs.getString("task_id"), rs.getString("workspace_id")});
        int reopened = 0;
        for (String[] row : due) {
            try {
                if (taskSyncService.reopenAfterClientFeedback(row[0], row[1])) {
                    reopened++;
                }
            } catch (RuntimeException e) {
                // One task's failure must not stop the rest; it is picked up again next minute.
                log.error("VX-E06: reopen after client feedback failed for taskId={}", row[0], e);
            }
        }
        if (reopened > 0) {
            log.info("VX-E06: reopened {} task(s) after client feedback went quiet", reopened);
        }
    }
}
