package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService.Window;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * T2 — the ONE reading of "a client's feedback window" ({@link ClientFeedbackReopenService} javadoc), as SQL. The job,
 * the re-check at fire time and the client page's {@code reopensAt} all run this statement, so they cannot disagree.
 *
 * <p>Per task, the latest qualifying comment wins (each new one restarts the 30 minutes): public
 * ({@code isInternal = false}), by a client ({@code guestSessionId}, never an {@code authorId}), not deleted, on the HEAD
 * of a live cut of the task that the task's live client link (CLIENT_BOARD — what Approve &amp; send creates) shows,
 * written THROUGH that link ({@code shareLinkId}) while it still takes comments, after T2 started counting and after the
 * task last entered A5. Never counted: a comment on an older version (a link showing every version), one written through
 * another link of the same cut (a staff-made link for a director or a subcontractor is not the client — §7.2 T2 step 6),
 * any comment once the agency closed comments on the client link (step 6), or one written while T2 or C2 was off (the
 * stamp moves on when they come back).
 *
 * <p>Timestamps are server wall time ({@code timestamp} columns written with the system zone), compared with each other
 * only — the caller turns them into an instant.
 */
@Component
@RequiredArgsConstructor
class ClientFeedbackWindows {

    /** {@link SharesServiceImpl#PRIMARY_SHARE_NAME}: the task's client link. */
    private static final String CLIENT_BOARD = SharesServiceImpl.PRIMARY_SHARE_NAME;
    private static final String AWAITING = "AWAITING";

    /**
     * {@code WorkspaceSettings} is joined, not left-joined: T2 (like every switch since V70) is off by default, so a
     * workspace without a row has no window. The "last sent" fallback is the T2 stamp, so a task sent before history rows
     * existed still counts comments from after T2 was switched on, and only those.
     */
    static final String WINDOW_SQL = """
            SELECT t.id AS task_id, t."workspaceId" AS workspace_id,
                   lc.id AS comment_id, lc."createdAt" AS comment_at, lc."versionId" AS version_id, lc.asset_id
              FROM "Task" t
              JOIN "WorkspaceSettings" s ON s."workspaceId" = t."workspaceId"
             CROSS JOIN LATERAL (
                   SELECT c.id, c."createdAt", c."versionId", a.id AS asset_id
                     FROM "ReviewAsset" a
                     JOIN "ReviewComment" c ON c."versionId" = a."currentVersionId"
                    WHERE a."taskId" = t.id
                      AND a."workspaceId" = t."workspaceId"
                      AND a."deletedAt" IS NULL
                      AND c."isInternal" = false
                      AND c."guestSessionId" IS NOT NULL
                      AND c."deletedAt" IS NULL
                      AND c."createdAt" > s."reopenAfterClientFeedbackSince"
                      AND c."createdAt" > COALESCE((SELECT max(h."createdAt") FROM "TaskStatusHistory" h
                                                     WHERE h."taskId" = t.id AND h."toStatus" = :sent
                                                       AND h.outcome = 'CHANGED'),
                                                    s."reopenAfterClientFeedbackSince")
                      AND EXISTS (SELECT 1
                                    FROM "ShareLink" l
                                    JOIN "ShareLinkItem" i ON i."shareLinkId" = l.id
                                   WHERE l."taskId" = t.id
                                     AND l."workspaceId" = t."workspaceId"
                                     AND l.name = :clientBoard
                                     AND l."revokedAt" IS NULL
                                     AND (l."expiresAt" IS NULL OR l."expiresAt" > :now)
                                     AND l."allowComments"
                                     AND c."shareLinkId" = l.id
                                     AND i."assetId" = a.id)
                    ORDER BY c."createdAt" DESC, c.id DESC
                    LIMIT 1) lc
             WHERE t.status = :sent
               AND t."isArchived" = false
               AND t."clientReview" = :awaiting
               AND s."reopenAfterClientFeedback"
               AND s."moveOnClientChanges"
               AND s."reopenAfterClientFeedbackSince" IS NOT NULL
            """;

    static final String DUE_SQL = WINDOW_SQL + """
               AND lc."createdAt" <= :quietSince
             ORDER BY lc."createdAt", t.id
             LIMIT :limit
            """;

    static final String FOR_TASKS_SQL = WINDOW_SQL + """
               AND t.id IN (:taskIds)
            """;

    /**
     * W5-A — the clients behind one window: every guest whose qualifying comment (the same predicates as
     * {@link #WINDOW_SQL}'s lateral, on any live cut of the task) is in it, up to its last comment — the people the T2
     * reopen speaks for (AC31: one client message each for the whole window). Earliest commenter first.
     */
    static final String COMMENTERS_SQL = """
            SELECT c."guestSessionId" AS guest_session_id, g.name AS name, g.email AS email,
                   min(c."createdAt") AS first_at
              FROM "Task" t
              JOIN "WorkspaceSettings" s ON s."workspaceId" = t."workspaceId"
              JOIN "ReviewAsset" a ON a."taskId" = t.id AND a."workspaceId" = t."workspaceId" AND a."deletedAt" IS NULL
              JOIN "ReviewComment" c ON c."versionId" = a."currentVersionId"
              LEFT JOIN "GuestSession" g ON g.id = c."guestSessionId"
             WHERE t.id = :taskId
               AND c."isInternal" = false
               AND c."guestSessionId" IS NOT NULL
               AND c."deletedAt" IS NULL
               AND c."createdAt" > s."reopenAfterClientFeedbackSince"
               AND c."createdAt" > COALESCE((SELECT max(h."createdAt") FROM "TaskStatusHistory" h
                                              WHERE h."taskId" = t.id AND h."toStatus" = :sent
                                                AND h.outcome = 'CHANGED'),
                                             s."reopenAfterClientFeedbackSince")
               AND c."createdAt" <= :until
               AND EXISTS (SELECT 1
                             FROM "ShareLink" l
                             JOIN "ShareLinkItem" i ON i."shareLinkId" = l.id
                            WHERE l."taskId" = t.id
                              AND l."workspaceId" = t."workspaceId"
                              AND l.name = :clientBoard
                              AND l."revokedAt" IS NULL
                              AND (l."expiresAt" IS NULL OR l."expiresAt" > :now)
                              AND l."allowComments"
                              AND c."shareLinkId" = l.id
                              AND i."assetId" = a.id)
             GROUP BY c."guestSessionId", g.name, g.email
             ORDER BY first_at, c."guestSessionId"
            """;

    /** One client of a window (W5-A). */
    record Commenter(String guestSessionId, String name, String email) {
    }

    /** The clients whose comments make up the window of {@code taskId} that ends at {@code until} (its last comment). */
    List<Commenter> commenters(String taskId, LocalDateTime until, LocalDateTime now) {
        return jdbc.query(COMMENTERS_SQL, base(now).addValue("taskId", taskId).addValue("until", until),
                (rs, i) -> new Commenter(rs.getString("guest_session_id"), rs.getString("name"), rs.getString("email")));
    }

    private static final RowMapper<Window> ROW = (rs, i) -> new Window(
            rs.getString("task_id"), rs.getString("workspace_id"), rs.getString("comment_id"),
            rs.getObject("comment_at", LocalDateTime.class), rs.getString("asset_id"), rs.getString("version_id"));

    private final NamedParameterJdbcTemplate jdbc;

    /** Windows whose last comment is at or before {@code quietSince}, oldest first. */
    List<Window> due(LocalDateTime now, LocalDateTime quietSince, int limit) {
        return jdbc.query(DUE_SQL, base(now).addValue("quietSince", quietSince).addValue("limit", limit), ROW);
    }

    /** The open windows of these tasks, by task id (tasks without one are absent). */
    Map<String, Window> open(Collection<String> taskIds, LocalDateTime now) {
        Map<String, Window> out = new LinkedHashMap<>();
        if (taskIds == null || taskIds.isEmpty()) {
            return out;
        }
        for (Window w : jdbc.query(FOR_TASKS_SQL, base(now).addValue("taskIds", List.copyOf(taskIds)), ROW)) {
            out.put(w.taskId(), w);
        }
        return out;
    }

    Optional<Window> open(String taskId, LocalDateTime now) {
        return Optional.ofNullable(open(List.of(taskId), now).get(taskId));
    }

    private static MapSqlParameterSource base(LocalDateTime now) {
        return new MapSqlParameterSource()
                .addValue("sent", TaskStatusCatalog.REVIEW_A5)
                .addValue("awaiting", AWAITING)
                .addValue("clientBoard", CLIENT_BOARD)
                .addValue("now", now);
    }
}
