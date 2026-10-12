package xyz.hustlytasker.task.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Spec v2 §7.3 switch T5 "Remind when a task sits still" (W5-B) — the SQL of {@code TaskIdleReminderScheduler}: which
 * tasks have waited long enough, and the one conditional UPDATE that claims a reminder.
 *
 * <h2>The table (§7.3), in one place</h2>
 * <ul>
 *   <li><b>{@link Rule#MANAGER_REVIEW}</b> — A2, A4, A7 (waiting for the manager's review): the manager, after
 *       {@code idleManagerReviewDays} (default 1).</li>
 *   <li><b>{@link Rule#EDITOR_FIX}</b> — A3, A6 (waiting for the editor's fix): the editor (assignee — none, no reminder),
 *       after {@code idleEditorFixDays} (default 1).</li>
 *   <li><b>{@link Rule#CLIENT}</b> — A5 (waiting for the client): the manager, so they chase the client, after
 *       {@code idleClientDays} (default 3).</li>
 *   <li><b>{@link Rule#CLIENT_ANSWERED}</b> — A5 where the client already answered ({@code clientReview} APPROVED, or
 *       CHANGES while C2 is off so the status stayed): the task now waits for the MANAGER (mark it Completed / move it on),
 *       so it is the manager-review sub-item and threshold that apply, not the client's — counted from the ANSWER
 *       (V74 {@code "clientAnsweredAt"}), never from the A5 entry: a manager who was told "the client approved vN" a
 *       minute ago has not waited for days (W5 fix, 11-G2).</li>
 * </ul>
 * Never the legacy Revision status (T5i) nor anything closed or archived: only these six statuses are named, never a broad
 * review set.
 *
 * <h2>When a task is due (T5e, T5f, T5h)</h2>
 * {@link #WAITING_SINCE} {@code <= now - N x 24h}: the wait began when the task ENTERED its status ({@code
 * "statusChangedAt"}, V72: stamped by a trigger on every path; calendar days, weekends included) or, for an A5 the client
 * answered, when the client answered ({@code "clientAnsweredAt"}, V74: stamped by a trigger whenever {@code clientReview}
 * becomes APPROVED/CHANGES — /r/, the portal and T2 alike) if that is later; but never before T5 was switched on
 * ({@code "WorkspaceSettings"."remindWhenIdleSince"}, V75, owner decision 2026-10-08: switching T5 on never reminds about
 * waits that started before — a task idle for a week is reminded N days after T5 was switched on, if it still waits); and
 * not yet reminded for this wait ({@code "idleRemindedForStatusAt"} differs). Switching T5 off and on again stamps it anew,
 * so a wait already reminded is counted afresh from the new switch-on. The switch, the sub-item and N are read from {@code "WorkspaceSettings"}
 * in the SAME statement, every run — a changed day count applies from the next scan, and a switch turned off stops
 * everything at once (R12). A workspace without a settings row runs on the defaults, T5 off (V70): the scan's
 * {@code LEFT JOIN} + {@code COALESCE(..., false)} and the claim's inner join both read it so.
 *
 * <h2>Claimed once (R8, R12)</h2>
 * {@link #claim} is ONE {@code UPDATE ... SET "idleRemindedForStatusAt" =} {@link #WAITING_SINCE} that re-checks
 * everything the scan checked, as the task and the settings are NOW: same wait, still due, switch and sub-item still on,
 * workspace still ACTIVE, not archived. Only the caller whose UPDATE landed reminds; a re-run, a second instance, a task
 * that moved or a switch turned off between the scan and the write all get nothing. Re-entering the status moves
 * {@code statusChangedAt}, and a client's answer at A5 moves {@code clientAnsweredAt}, so the next wait is counted afresh:
 * an A5 already reminded as "waiting for the client" is reminded once more when the client then answers and the manager
 * sits on it. Deleting the notification does not re-arm it: the stamp is on the task.
 *
 * <p>Same filters as the deadline sweep: ACTIVE workspaces only (a trashed or suspended workspace refuses every manual
 * write), and never a task a rollover carried into a newer month ({@link TaskDeadlineSweepRepository#NOT_ROLLED_OVER} —
 * the copy carries the wait, with its entry time and stamp, and is reminded instead).
 */
@Repository
@RequiredArgsConstructor
public class TaskIdleReminderRepository {

    /** The §7.3 sub-item a waiting task falls under — see the class javadoc. */
    public enum Rule {
        MANAGER_REVIEW,
        EDITOR_FIX,
        CLIENT,
        CLIENT_ANSWERED
    }

    /** A task the scan found due: claim it with the wait start ({@link #WAITING_SINCE}) it was found with. */
    public record Candidate(String taskId, LocalDateTime waitingSince) {
    }

    /**
     * A claimed reminder, read back from the claiming UPDATE — the task as it is now, and the rule and N that applied.
     * {@code waitingSince} is the dedupe value ({@link #WAITING_SINCE}, never before T5 was switched on); {@code
     * waitStartedAt} is when the wait really began ({@link #WAIT_STARTED}), which the reminder's text shows.
     */
    public record Claimed(String taskId,
                          String title,
                          String status,
                          String workspaceId,
                          String workspaceName,
                          String assigneeId,
                          String assignedById,
                          String managerId,
                          String clientReview,
                          LocalDateTime waitingSince,
                          LocalDateTime waitStartedAt,
                          Rule rule,
                          int days) {
    }

    /** Waiting for the manager's review (A2, A4, A7). */
    public static final Set<String> MANAGER_REVIEW_STATUSES =
            Set.of(TaskStatusCatalog.REVIEW_A2, TaskStatusCatalog.REVIEW_A4, TaskStatusCatalog.REVIEW_A7);
    /** Waiting for the editor's fix (A3, A6). */
    public static final Set<String> EDITOR_FIX_STATUSES = Set.of(TaskStatusCatalog.REVIEW_A3, TaskStatusCatalog.REVIEW_A6);
    /** Waiting for the client (A5). */
    public static final String CLIENT_STATUS = TaskStatusCatalog.REVIEW_A5;
    /**
     * {@code Task.clientReview} once the client has answered (review's and portal's own constants: APPROVED, CHANGES). At A5
     * the task then waits for the manager.
     */
    public static final Set<String> CLIENT_ANSWERED_REVIEWS = Set.of("APPROVED", "CHANGES");

    static final String REASON = "Spec v2 §7.3 T5 idle-reminder scan over the WHOLE system (a scheduled job has no current "
            + "workspace); results only become reminders to each task's own editor and managers, never a response.";

    /** An A5 the client already answered: it waits for the manager now. */
    private static final String CLIENT_ANSWERED_A5 = "(t.status = :client AND t.\"clientReview\" IN (:clientAnswered))";
    private static final String WAITS_FOR_MANAGER = "(t.status IN (:managerReview) OR " + CLIENT_ANSWERED_A5 + ")";
    private static final String WAITS_FOR_EDITOR = "(t.status IN (:editorFix) AND t.\"assigneeId\" IS NOT NULL)";
    private static final String WAITS_FOR_CLIENT =
            "(t.status = :client AND COALESCE(t.\"clientReview\", '') NOT IN (:clientAnswered))";

    /**
     * When the current wait began: the entry into the status, or, for an A5 the client answered, the answer when that is
     * later (GREATEST skips a NULL: an answer from before V74 counts from the entry, as it did).
     */
    static final String WAIT_STARTED = "(CASE WHEN " + CLIENT_ANSWERED_A5
            + " THEN GREATEST(t.\"statusChangedAt\", t.\"clientAnsweredAt\") ELSE t.\"statusChangedAt\" END)";

    /**
     * What the threshold counts from, and the dedupe value: {@link #WAIT_STARTED}, but never before T5 was last switched on
     * (V75 {@code "remindWhenIdleSince"} of the settings row {@code s}; GREATEST skips a NULL, so a row without the stamp
     * counts from the wait itself).
     */
    static final String WAITING_SINCE = "GREATEST(" + WAIT_STARTED + ", s.\"remindWhenIdleSince\")";

    /** "Waiting for at least N days", N read from the settings row {@code s} (24h x N: no zone, no DST). */
    private static String waitedDays(String daysColumn) {
        return WAITING_SINCE + " <= CAST(:now AS timestamp) - s.\"" + daysColumn + "\" * INTERVAL '1 day'";
    }

    /**
     * The whole T5 rule over {@code t} ("Task") and {@code s} ("WorkspaceSettings") — the scan's filter AND the claim's
     * re-check, one string so the two can never disagree.
     */
    static final String DUE = "COALESCE(s.\"remindWhenIdle\", false) "
            + "AND t.\"isArchived\" = false "
            + "AND t.\"idleRemindedForStatusAt\" IS DISTINCT FROM " + WAITING_SINCE + " "
            + "AND ((" + WAITS_FOR_MANAGER + " AND COALESCE(s.\"idleManagerReviewEnabled\", false) AND "
            + waitedDays("idleManagerReviewDays") + ") "
            + "OR (" + WAITS_FOR_EDITOR + " AND COALESCE(s.\"idleEditorFixEnabled\", false) AND "
            + waitedDays("idleEditorFixDays") + ") "
            + "OR (" + WAITS_FOR_CLIENT + " AND COALESCE(s.\"idleClientEnabled\", false) AND "
            + waitedDays("idleClientDays") + ")) "
            + "AND " + TaskDeadlineSweepRepository.NOT_ROLLED_OVER;

    /** The rule the claimed task fell under, and its N — evaluated on the same row as {@link #DUE}. */
    private static final String RULE = "CASE WHEN t.status IN (:managerReview) THEN 'MANAGER_REVIEW' "
            + "WHEN t.status IN (:editorFix) THEN 'EDITOR_FIX' "
            + "WHEN " + WAITS_FOR_MANAGER + " THEN 'CLIENT_ANSWERED' "
            + "ELSE 'CLIENT' END";
    private static final String DAYS = "CASE WHEN " + WAITS_FOR_MANAGER + " THEN s.\"idleManagerReviewDays\" "
            + "WHEN t.status IN (:editorFix) THEN s.\"idleEditorFixDays\" "
            + "ELSE s.\"idleClientDays\" END";

    static final String FIND_DUE_SQL = "SELECT t.id, " + WAITING_SINCE + " AS \"waitingSince\" "
            + "FROM \"Task\" t "
            + "JOIN \"Workspace\" w ON w.id = t.\"workspaceId\" AND w.status = 'ACTIVE' "
            + "LEFT JOIN \"WorkspaceSettings\" s ON s.\"workspaceId\" = t.\"workspaceId\" "
            + "WHERE " + DUE + " "
            + "ORDER BY \"waitingSince\", t.id "
            + "LIMIT :limit";

    static final String CLAIM_SQL = "UPDATE \"Task\" t SET \"idleRemindedForStatusAt\" = " + WAITING_SINCE + " "
            + "FROM \"Workspace\" w, \"WorkspaceSettings\" s "
            + "WHERE t.id = :taskId AND " + WAITING_SINCE + " = :since "
            + "AND w.id = t.\"workspaceId\" AND w.status = 'ACTIVE' AND s.\"workspaceId\" = t.\"workspaceId\" "
            + "AND " + DUE + " "
            + "RETURNING t.id, t.title, t.status, t.\"workspaceId\", w.name AS \"workspaceName\", t.\"assigneeId\", "
            + "t.\"assignedById\", t.\"managerId\", t.\"clientReview\", " + WAITING_SINCE + " AS \"waitingSince\", "
            + WAIT_STARTED + " AS \"waitStartedAt\", " + RULE + " AS rule, "
            + DAYS + " AS days";

    private final NamedParameterJdbcTemplate jdbc;

    /** Up to {@code limit} due tasks, longest-waiting first, as of {@code now} (the app's clock — see the scheduler). */
    @CrossWorkspaceQuery(REASON)
    public List<Candidate> findDue(LocalDateTime now, int limit) {
        return jdbc.query(FIND_DUE_SQL, rules(now).addValue("limit", limit),
                (rs, i) -> new Candidate(rs.getString("id"), rs.getObject("waitingSince", LocalDateTime.class)));
    }

    /**
     * Claims the reminder for the wait that began at {@code since} ({@link #WAITING_SINCE}) of {@code taskId} if it is
     * still due as of {@code now} — see the class javadoc. Empty when another run already claimed it, or the task or the settings changed since the scan.
     */
    public Optional<Claimed> claim(String taskId, LocalDateTime since, LocalDateTime now) {
        List<Claimed> claimed = jdbc.query(CLAIM_SQL,
                rules(now).addValue("taskId", taskId, Types.VARCHAR).addValue("since", since, Types.TIMESTAMP),
                (rs, i) -> new Claimed(
                        rs.getString("id"),
                        rs.getString("title"),
                        rs.getString("status"),
                        rs.getString("workspaceId"),
                        rs.getString("workspaceName"),
                        rs.getString("assigneeId"),
                        rs.getString("assignedById"),
                        rs.getString("managerId"),
                        rs.getString("clientReview"),
                        rs.getObject("waitingSince", LocalDateTime.class),
                        rs.getObject("waitStartedAt", LocalDateTime.class),
                        Rule.valueOf(rs.getString("rule")),
                        rs.getInt("days")));
        return claimed.stream().findFirst();
    }

    private static MapSqlParameterSource rules(LocalDateTime now) {
        return new MapSqlParameterSource()
                .addValue("now", now, Types.TIMESTAMP)
                .addValue("managerReview", MANAGER_REVIEW_STATUSES)
                .addValue("editorFix", EDITOR_FIX_STATUSES)
                .addValue("client", CLIENT_STATUS, Types.VARCHAR)
                .addValue("clientAnswered", CLIENT_ANSWERED_REVIEWS);
    }
}
