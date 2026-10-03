package xyz.hustlytasker.task.util;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Outcome;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Source;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Types;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Spec v2 §14 / principle 4 / AC53 — the ONE place that writes {@code TaskStatusHistory}. Every path that changes
 * {@code Task.status} calls {@link #changed} right after its CAS succeeded; every automation that looked at a task and
 * decided not to move it calls {@link #skipped}.
 *
 * <ul>
 *   <li><b>{@link #changed} is part of the move.</b> {@code MANDATORY}: it joins the caller's transaction, so the status and
 *       its row commit — or roll back — together; a path that forgot its transaction fails loudly in tests instead of
 *       writing a row that can outlive (or miss) its move. A bad argument is a programming error and throws.</li>
 *   <li><b>{@link #skipped} is best effort.</b> It never throws into the caller's main action, and — the part a try/catch
 *       alone does not give — it never leaves the caller's transaction broken either. A JPA write that fails inside a
 *       joined transaction has already marked it rollback-only (Spring's interceptor, Hibernate's exception converter)
 *       and Postgres has aborted it before any catch runs: the caller would then fail at commit, e.g. a T1 skip sinking
 *       the approver's own approval (§15: the side record is never the action). So a skip row is one plain JDBC
 *       statement that cannot hit a constraint (the task and guest session are checked inside it, a duplicate is
 *       {@code ON CONFLICT DO NOTHING}), run under its own savepoint; whatever still goes wrong is rolled back to that
 *       savepoint, logged and dropped. It still writes inside the caller's transaction, so a skip row never claims a
 *       decision that was rolled back. R8: a skip carrying an {@code eventKey} is written once per (task, switch,
 *       event) — a replayed READY or a re-run sweep adds nothing; V67's partial unique index enforces it.</li>
 * </ul>
 *
 * <p><b>saveAndFlush, never save:</b> nearly every status CAS in this codebase is {@code @Modifying(clearAutomatically)}; a
 * history insert left in the persistence context before the NEXT such query is silently thrown away (F17-1, the trap
 * {@code TaskSyncServiceImpl.flipStatusForGuest} documents).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskStatusRecorder {

    /**
     * One skip row, or nothing. Every value the table checks is either fixed here or comes from a Java enum, the FKs are
     * tested in the statement itself (a task deleted meanwhile writes nothing; a guest session deleted meanwhile is
     * recorded as null, like its SET NULL FK would), and a duplicate event hits V67's partial unique index — absorbed.
     */
    static final String INSERT_SKIP_SQL = """
            INSERT INTO "TaskStatusHistory" (id, "taskId", "fromStatus", "toStatus", "changedByUserId",
                                             "changedByGuestSessionId", source, reason, "createdAt", outcome,
                                             "skipReason", "trigger", "switchCode", "actorType", "actorName",
                                             "actorEmail", "assetId", "versionId", "versionNumber", "eventKey")
            SELECT :id, t.id, :fromStatus, :toStatus, :changedByUserId,
                   (SELECT g.id FROM "GuestSession" g WHERE g.id = :guestSessionId), :source, :reason, :createdAt,
                   'SKIPPED', :skipReason, :trigger, :switchCode, :actorType, :actorName,
                   :actorEmail, :assetId, :versionId, :versionNumber, :eventKey
              FROM "Task" t
             WHERE t.id = :taskId
            ON CONFLICT DO NOTHING
            """;

    private final TaskStatusHistoryRepository historyRepository;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    /** One row for a real move. Call it after the CAS reported 1 row, in the same transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public TaskStatusHistory changed(TaskStatusChange change) {
        check(change);
        return historyRepository.saveAndFlush(toRow(change, Outcome.CHANGED, null, null));
    }

    /**
     * {@link #changed} for many moves at once, with ONE flush — for a loop that creates rows in bulk (the monthly rollover
     * copies every live task). A flush per row there re-checks the whole persistence context each time: quadratic in
     * the number of tasks, inside a transaction with a timeout. Every change is checked before anything is written.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<TaskStatusHistory> changedAll(List<TaskStatusChange> changes) {
        if (changes == null || changes.isEmpty()) {
            return List.of();
        }
        changes.forEach(TaskStatusRecorder::check);
        List<TaskStatusHistory> rows = historyRepository.saveAll(
                changes.stream().map(c -> toRow(c, Outcome.CHANGED, null, null)).toList());
        historyRepository.flush();
        return rows;
    }

    /**
     * One row for an automation that did not move the task — {@code change.to()} is where it meant to go.
     *
     * @return true when a row was written, false when it was a duplicate of the same event or could not be written
     */
    public boolean skipped(TaskStatusChange change, SkipReason reason) {
        if (change == null || change.taskId() == null || change.to() == null || reason == null) {
            log.warn("Status history: skip row without taskId/target/reason dropped ({})", change);
            return false;
        }
        try {
            String eventKey = eventKey(change);
            boolean written = insertIsolated(skipParams(change, reason, eventKey)) > 0;
            if (written) {
                log.debug("Status history: skipped {} -> {} for taskId={} ({}, switch {}, trigger {})",
                        change.from(), change.to(), change.taskId(), reason, change.switchCode(), change.trigger());
            }
            return written;
        } catch (RuntimeException e) {
            // Never break the caller's main action over a skip row (§15: the side record is not the action). The
            // statement's own savepoint is already rolled back, so the caller's transaction is intact.
            log.error("Status history: could not record skip {} for taskId={}", reason, change.taskId(), e);
            return false;
        }
    }

    /**
     * The skip insert, under a savepoint when the caller has a transaction: Postgres aborts a whole transaction on a
     * failed statement unless it is rolled back to a savepoint first. Plain JDBC on the transaction's own connection, so
     * neither Spring's transaction interceptor nor Hibernate sees the failure and marks the caller rollback-only.
     * Without a transaction the statement autocommits on its own and a failure is already contained.
     */
    private int insertIsolated(MapSqlParameterSource params) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            return jdbc.update(INSERT_SKIP_SQL, params);
        }
        DataSource dataSource = jdbc.getJdbcTemplate().getDataSource();
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            Savepoint savepoint = connection.setSavepoint();
            int rows;
            try {
                rows = jdbc.update(INSERT_SKIP_SQL, params);
            } catch (RuntimeException e) {
                connection.rollback(savepoint);
                throw e;
            }
            connection.releaseSavepoint(savepoint);
            return rows;
        } catch (SQLException e) {
            throw new DataAccessResourceFailureException("Status history: savepoint around a skip row failed", e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    /** The event identity, namespaced by switch: one READY may legitimately be skipped by T3 AND by another automation. */
    static String eventKey(TaskStatusChange change) {
        if (change.eventKey() == null || change.eventKey().isBlank()) {
            return null;
        }
        return (change.switchCode() == null ? "-" : change.switchCode().name()) + ":" + change.eventKey();
    }

    private static void check(TaskStatusChange change) {
        if (change == null || change.taskId() == null || change.to() == null) {
            throw new IllegalArgumentException("A status history row needs a taskId and a target status");
        }
    }

    /**
     * Every value is bound with its SQL type: in {@code INSERT ... SELECT} Postgres types an untyped parameter as text,
     * which an integer column would refuse — and a typed null needs no metadata round trip.
     */
    private MapSqlParameterSource skipParams(TaskStatusChange change, SkipReason reason, String eventKey) {
        TaskStatusHistory row = toRow(change, Outcome.SKIPPED, reason, eventKey);
        return new MapSqlParameterSource()
                .addValue("id", UUID.randomUUID().toString(), Types.VARCHAR)
                .addValue("taskId", row.getTaskId(), Types.VARCHAR)
                .addValue("fromStatus", row.getFromStatus(), Types.VARCHAR)
                .addValue("toStatus", row.getToStatus(), Types.VARCHAR)
                .addValue("changedByUserId", row.getChangedByUserId(), Types.VARCHAR)
                .addValue("guestSessionId", row.getChangedByGuestSessionId(), Types.VARCHAR)
                .addValue("source", row.getSource().name(), Types.VARCHAR)
                .addValue("reason", row.getReason(), Types.VARCHAR)
                .addValue("createdAt", row.getCreatedAt(), Types.TIMESTAMP)
                .addValue("skipReason", row.getSkipReason().name(), Types.VARCHAR)
                .addValue("trigger", row.getTrigger().name(), Types.VARCHAR)
                .addValue("switchCode", row.getSwitchCode() == null ? null : row.getSwitchCode().name(), Types.VARCHAR)
                .addValue("actorType", row.getActorType().name(), Types.VARCHAR)
                .addValue("actorName", row.getActorName(), Types.VARCHAR)
                .addValue("actorEmail", row.getActorEmail(), Types.VARCHAR)
                .addValue("assetId", row.getAssetId(), Types.VARCHAR)
                .addValue("versionId", row.getVersionId(), Types.VARCHAR)
                .addValue("versionNumber", row.getVersionNumber(), Types.INTEGER)
                .addValue("eventKey", row.getEventKey(), Types.VARCHAR);
    }

    private TaskStatusHistory toRow(TaskStatusChange change, Outcome outcome, SkipReason skipReason, String eventKey) {
        ActorType actorType = change.actorType() != null ? change.actorType() : deriveActorType(change);
        return TaskStatusHistory.builder()
                .taskId(change.taskId())
                .fromStatus(change.from())
                .toStatus(change.to())
                .changedByUserId(change.actorUserId())
                .changedByGuestSessionId(change.guestSessionId())
                .source(change.source() != null ? change.source() : sourceFor(actorType))
                .reason(change.reason())
                .createdAt(LocalDateTime.now(clock))
                .outcome(outcome)
                .skipReason(skipReason)
                .trigger(change.trigger() != null ? change.trigger() : Trigger.OTHER)
                .switchCode(change.switchCode())
                .actorType(actorType)
                .actorName(change.actorName())
                .actorEmail(change.actorEmail())
                .assetId(change.assetId())
                .versionId(change.versionId())
                .versionNumber(change.versionNumber())
                .eventKey(eventKey)
                .build();
    }

    private static ActorType deriveActorType(TaskStatusChange change) {
        if (change.actorUserId() != null) {
            return ActorType.USER;
        }
        return change.guestSessionId() != null ? ActorType.CLIENT : ActorType.SYSTEM;
    }

    /** The legacy V7 column, kept for its readers: staff and AI act through internal endpoints. */
    static Source sourceFor(ActorType actorType) {
        return switch (actorType) {
            case CLIENT -> Source.GUEST;
            case SYSTEM -> Source.SYSTEM;
            case USER, AI -> Source.INTERNAL;
        };
    }
}
