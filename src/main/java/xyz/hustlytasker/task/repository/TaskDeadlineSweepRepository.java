package xyz.hustlytasker.task.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Spec v2 §9.6 (W2) — the SQL of the deadline sweep ({@code TaskDeadlineScheduler}), in one place with the table it owns,
 * {@code "TaskDeadlineMark"} (V68).
 *
 * <ul>
 *   <li><b>Switch C3 is read in SQL</b>: {@code LEFT JOIN "WorkspaceSettings"} with {@code COALESCE(..., false)} — a
 *       workspace that never saved its settings runs on the default (C3 off since V70, owner decision 2026-10-04), the same
 *       rule as {@code AutomationSwitches}. LEFT, not INNER: the {@code :c3 = false} finder must still see those workspaces,
 *       so their D1 skip is recorded (C3_OFF + its SWITCH_OFF row) and binds after an admin turns C3 on.</li>
 *   <li><b>The finders compare the {@code deadline} column, which is the due moment</b> (V103: UTC, an all-day deadline
 *       stored as the end of its day in its own zone), with the UTC "now" ({@code TaskDeadlines.now}); the caller re-checks
 *       with {@code TaskDeadlines} — one rule.</li>
 *   <li><b>A mark is claimed, never checked-then-inserted</b>: {@code INSERT ... ON CONFLICT DO NOTHING}, and only the caller
 *       whose insert landed sends — R8 across re-runs and instances. The claim re-checks the task as it is NOW (deadline
 *       unchanged, still in the group, not archived, same editor, C3 still on, workspace still ACTIVE, not rolled over),
 *       so a task that moved between the finder and the claim gets no stale notice.</li>
 *   <li><b>A C3 mark binds both ways</b> (§7.1, "không áp ngược"): a deadline that passed while C3 was off
 *       ({@code C3_OFF} for production, {@code C3_OFF_REVIEW} for the review group) is skipped by D1 and D2 after C3 comes
 *       back on. Only a new deadline value is a new event.</li>
 *   <li><b>C3 counts from when it was switched on</b> (V75 {@code "markOverdueAndRemindSince"}, UTC like the deadlines
 *       since V103): a deadline that fell due BEFORE C3 was last switched on passed while C3 was off, even when no hourly
 *       off-pass ran in between to mark it (C3 turned on right after V70, or between two :00 runs). The finders read
 *       such a deadline as one of a C3-off workspace ({@link #C3_FOR_DEADLINE}): the off-pass records its skip and mark,
 *       and D1/D2 never act on it. A NULL stamp with C3 on (a row written outside the settings service) reads as "on since
 *       always".</li>
 *   <li><b>Only ACTIVE workspaces</b>: a trashed or suspended workspace refuses every manual write
 *       ({@code TaskAccessGuard.loadActiveWorkspace}); the sweep neither moves its tasks nor sends notices about tasks
 *       nobody can open.</li>
 *   <li><b>Never a rolled-over source</b>: a rollover copies a live task into the new month and leaves the source live in
 *       the old one (same status, editor, deadline). The copy's first history row points back at it
 *       ({@link TaskStatusHistory#REASON_ROLLED_OVER_FROM}); a source with such a row is the copy's business, otherwise
 *       every reminder and overdue notice would go out twice (§11, R8).</li>
 * </ul>
 * Every finder is cross-workspace by nature (a scheduled sweep has no "current workspace"); nothing it returns leaves the
 * server except as a notice to the task's own editor and managers.
 */
@Repository
@RequiredArgsConstructor
public class TaskDeadlineSweepRepository {

    /** What a {@code "TaskDeadlineMark"} row records — the CHECK of V68. */
    public enum Kind {
        REMIND_24H,
        REMIND_1H,
        OVERDUE_D1,
        OVERDUE_D2,
        /** D1/E2 skipped because C3 was off — its SWITCH_OFF history row is written with it. */
        C3_OFF,
        /** A review-group task's deadline passed while C3 was off — no row (D2 moves nothing), the mark only. */
        C3_OFF_REVIEW
    }

    static final String SWEEP_REASON = "Spec v2 §9.6 deadline sweep over the WHOLE system (a scheduled job has no current "
            + "workspace); results only become notices to each task's own editor and managers, never a response.";

    /** {@code userId} of a task-level mark (D1/D2 notices, C3_OFF): claimed once for the task, recipients resolved after. */
    public static final String TASK_LEVEL = "";

    private static final String SETTINGS_JOIN =
            "LEFT JOIN \"WorkspaceSettings\" s ON s.\"workspaceId\" = t.\"workspaceId\" ";
    /** See the class javadoc: a trashed or suspended workspace is not swept. */
    private static final String ACTIVE_WORKSPACE_JOIN =
            "JOIN \"Workspace\" w ON w.id = t.\"workspaceId\" AND w.status = 'ACTIVE' ";
    private static final String C3_ON = "COALESCE(s.\"markOverdueAndRemind\", false)";
    /**
     * The due instant in SQL — {@code TaskDeadlines.dueAt}. V103: the stored value IS the due moment (UTC; an all-day
     * deadline was stored as 23:59:59 of its day in its own zone), so the old "+23:59:59 at 00:00" shift is gone.
     */
    static final String DUE_AT = "t.deadline";
    /**
     * C3 was on when THIS deadline fell due (or will be): C3 is on and was switched on no later than the due instant
     * (V75, see class javadoc). For a deadline still ahead this is just "C3 on".
     */
    static final String C3_FOR_DEADLINE = "(" + C3_ON + " AND (s.\"markOverdueAndRemindSince\" IS NULL OR "
            + DUE_AT + " >= s.\"markOverdueAndRemindSince\"))";
    /** See the class javadoc: a task carried into a newer month is swept as its copy, never as itself. */
    // Package-visible: the T5 idle-reminder scan (TaskIdleReminderRepository) skips the same rolled-over sources.
    static final String NOT_ROLLED_OVER = "NOT EXISTS (SELECT 1 FROM \"TaskStatusHistory\" h "
            + "WHERE h.\"trigger\" = 'ROLLOVER' AND h.reason = '" + TaskStatusHistory.REASON_ROLLED_OVER_FROM + "' || t.id) ";
    /** The rows every finder and the conditional claim start from: live tasks the sweep is allowed to act on. */
    private static final String LIVE_TASKS = "FROM \"Task\" t " + ACTIVE_WORKSPACE_JOIN + SETTINGS_JOIN
            + "WHERE t.\"isArchived\" = false AND " + NOT_ROLLED_OVER;
    // Native entity hydration must include Task's formula, just like Hibernate-generated SELECTs.
    private static final String TASK_COLUMNS = "SELECT t.*, task_property_catalog(t.\"profileId\",t.\"clientId\") AS \"legacyPropertyCatalog\" ";

    /**
     * D1/E2 — {@code :c3} picks the deadlines: on ⇒ flip, unless this deadline passed while C3 was off (either C3 mark, or
     * due before C3 was switched on — {@link #C3_FOR_DEADLINE}); off ⇒ the ones whose skip is not recorded yet for this
     * deadline (a review-group mark does not stand for it: the task was not in production then, and its D1 skip row still
     * has to be written).
     */
    private static final String PRODUCTION_PAST_DEADLINE = TASK_COLUMNS + LIVE_TASKS
            + "AND t.status IN (:statuses) AND t.\"assigneeId\" IS NOT NULL "
            + "AND t.deadline IS NOT NULL AND t.deadline < :now "
            + "AND " + C3_FOR_DEADLINE + " = :c3 "
            + "AND NOT EXISTS (SELECT 1 FROM \"TaskDeadlineMark\" m WHERE m.\"taskId\" = t.id AND m.deadline = t.deadline "
            + "AND (m.kind = 'C3_OFF' OR (:c3 AND m.kind = 'C3_OFF_REVIEW'))) "
            + "ORDER BY t.deadline";

    /**
     * Review group past its deadline. {@code :c3} on ⇒ D2: not yet notified for this deadline, and it did not pass while C3
     * was off. No assignee filter: the manager is told regardless. {@code :c3} off ⇒ the ones without a C3 mark for this
     * deadline yet (they get {@code C3_OFF_REVIEW}).
     */
    // D2 is also skipped when D1 already announced this same deadline (the task went Quá hạn, then a manager moved it into
    // review without a new deadline): editor and manager were told that deadline X was missed; §11 one notice per event.
    // The flag still shows. The other way round stays: D1 after D2 announces a status change (and pay), not just the deadline.
    private static final String REVIEW_PAST_DEADLINE = TASK_COLUMNS + LIVE_TASKS
            + "AND t.status IN (:statuses) "
            + "AND t.deadline IS NOT NULL AND t.deadline < :now "
            + "AND " + C3_FOR_DEADLINE + " = :c3 "
            + "AND NOT EXISTS (SELECT 1 FROM \"TaskDeadlineMark\" m WHERE m.\"taskId\" = t.id AND m.deadline = t.deadline "
            + "AND (m.kind IN ('C3_OFF', 'C3_OFF_REVIEW') OR (:c3 AND m.kind IN ('OVERDUE_D2', 'OVERDUE_D1')))) "
            + "ORDER BY t.deadline";

    /** Reminders — production with an editor, C3 on, deadline in (from, to], this milestone not yet sent to this editor. */
    private static final String REMINDER_CANDIDATES = TASK_COLUMNS + LIVE_TASKS
            + "AND t.status IN (:statuses) AND t.\"assigneeId\" IS NOT NULL "
            + "AND t.deadline > :from AND t.deadline <= :to "
            + "AND " + C3_FOR_DEADLINE + " "
            + "AND NOT EXISTS (SELECT 1 FROM \"TaskDeadlineMark\" m WHERE m.\"taskId\" = t.id "
            + "AND m.kind = :kind AND m.deadline = t.deadline AND m.\"userId\" = t.\"assigneeId\") "
            + "ORDER BY t.deadline";

    /** Unconditional claim (inside the transaction that just moved the task, or recorded its skip). */
    static final String CLAIM_SQL = """
            INSERT INTO "TaskDeadlineMark" ("taskId", kind, deadline, "userId")
            SELECT t.id, :kind, t.deadline, :userId
              FROM "Task" t
             WHERE t.id = :taskId AND t.deadline = :deadline
            ON CONFLICT DO NOTHING
            """;

    /** Claim while the task still is what the finder saw — see class javadoc. */
    static final String CLAIM_IF_STILL_SQL = "INSERT INTO \"TaskDeadlineMark\" (\"taskId\", kind, deadline, \"userId\") "
            + "SELECT t.id, :kind, t.deadline, :userId " + LIVE_TASKS
            + "AND t.id = :taskId AND t.deadline = :deadline AND t.status IN (:statuses) "
            + "AND " + C3_FOR_DEADLINE + " "
            + "AND (:userId = '' OR t.\"assigneeId\" = :userId) "
            + "ON CONFLICT DO NOTHING";

    // (COPY_MARKS_SQL / copyMarks — a rollover copy inheriting its source's marks — went with Roll over, payroll period round A.)

    @PersistenceContext
    private EntityManager entityManager;

    private final NamedParameterJdbcTemplate jdbc;

    /** D1/E2 candidates of the workspaces whose C3 equals {@code c3}; see {@link #PRODUCTION_PAST_DEADLINE}. */
    @CrossWorkspaceQuery(SWEEP_REASON)
    @Transactional(readOnly = true)
    public List<Task> findProductionPastDeadline(Collection<String> statuses, LocalDateTime now, boolean c3) {
        return tasks(PRODUCTION_PAST_DEADLINE, Map.of("statuses", statuses, "now", now, "c3", c3));
    }

    /** D2 candidates ({@code c3} on) or review tasks to mark C3_OFF_REVIEW ({@code c3} off); see {@link #REVIEW_PAST_DEADLINE}. */
    @CrossWorkspaceQuery(SWEEP_REASON)
    @Transactional(readOnly = true)
    public List<Task> findReviewPastDeadline(Collection<String> statuses, LocalDateTime now, boolean c3) {
        return tasks(REVIEW_PAST_DEADLINE, Map.of("statuses", statuses, "now", now, "c3", c3));
    }

    /** Reminder candidates whose raw deadline is in (from, to] and whose {@code kind} mark is missing for their editor. */
    @CrossWorkspaceQuery(SWEEP_REASON)
    @Transactional(readOnly = true)
    public List<Task> findReminderCandidates(Collection<String> statuses, LocalDateTime from, LocalDateTime to, Kind kind) {
        return tasks(REMINDER_CANDIDATES, Map.of("statuses", statuses, "from", from, "to", to, "kind", kind.name()));
    }

    /** {@code true} when this call wrote the mark (and so must act), {@code false} when it already existed. */
    public boolean claim(String taskId, Kind kind, LocalDateTime deadline, String userId) {
        return jdbc.update(CLAIM_SQL, params(taskId, kind, deadline, userId)) > 0;
    }

    /**
     * {@link #claim}, but only while the task is still in {@code statuses}, live (not archived, ACTIVE workspace, not rolled
     * over), with C3 on (and, per person, theirs).
     */
    public boolean claimIfStill(String taskId, Kind kind, LocalDateTime deadline, String userId,
                                Collection<String> statuses) {
        return jdbc.update(CLAIM_IF_STILL_SQL, params(taskId, kind, deadline, userId).addValue("statuses", statuses)) > 0;
    }

    private static MapSqlParameterSource params(String taskId, Kind kind, LocalDateTime deadline, String userId) {
        return new MapSqlParameterSource()
                .addValue("taskId", taskId, Types.VARCHAR)
                .addValue("kind", kind.name(), Types.VARCHAR)
                .addValue("deadline", deadline, Types.TIMESTAMP)
                .addValue("userId", userId == null ? TASK_LEVEL : userId, Types.VARCHAR);
    }

    @SuppressWarnings("unchecked")
    private List<Task> tasks(String sql, Map<String, Object> parameters) {
        jakarta.persistence.Query query = entityManager.createNativeQuery(sql, Task.class);
        parameters.forEach(query::setParameter);
        return query.getResultList();
    }
}
