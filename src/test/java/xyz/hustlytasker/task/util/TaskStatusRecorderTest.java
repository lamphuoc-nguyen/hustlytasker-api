package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Outcome;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SkipReason;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Source;
import xyz.hustlytasker.task.entity.TaskStatusHistory.SwitchCode;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;
import xyz.hustlytasker.task.repository.TaskStatusHistoryRepository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Savepoint;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Spec v2 §14 / R7 / R8 / AC53 — the one writer of task status history. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskStatusRecorderTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 3, 14, 35);

    @Mock private TaskStatusHistoryRepository repository;
    @Mock private NamedParameterJdbcTemplate jdbc;

    private TaskStatusRecorder recorder;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW.atZone(ZoneId.systemDefault()).toInstant(), ZoneId.systemDefault());
        recorder = new TaskStatusRecorder(repository, jdbc, clock);
        when(repository.saveAndFlush(any(TaskStatusHistory.class))).thenAnswer(inv -> inv.getArgument(0));
        when(repository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));
        when(jdbc.update(eq(TaskStatusRecorder.INSERT_SKIP_SQL), any(MapSqlParameterSource.class))).thenReturn(1);
    }

    private static TaskStatusChange.TaskStatusChangeBuilder t3Ready() {
        return TaskStatusChange.builder()
                .taskId("task-1").from("A3").to("A4")
                .trigger(Trigger.VIDEO_READY).switchCode(SwitchCode.T3).actorType(ActorType.SYSTEM)
                .actorUserId("editor-1").reason("autoSubmitRevisedVersions")
                .assetId("asset-1").versionId("v-3").versionNumber(3).eventKey("v-3");
    }

    private TaskStatusHistory saved() {
        ArgumentCaptor<TaskStatusHistory> row = ArgumentCaptor.forClass(TaskStatusHistory.class);
        verify(repository).saveAndFlush(row.capture());
        return row.getValue();
    }

    /** The parameters of the one skip-row statement. */
    private MapSqlParameterSource skipRow() {
        ArgumentCaptor<MapSqlParameterSource> params = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(eq(TaskStatusRecorder.INSERT_SKIP_SQL), params.capture());
        return params.getValue();
    }

    @Test
    void aChangeIsOneFlushedRowCarryingEveryField() {
        recorder.changed(t3Ready().build());

        TaskStatusHistory row = saved();
        assertEquals("task-1", row.getTaskId());
        assertEquals("A3", row.getFromStatus());
        assertEquals("A4", row.getToStatus());
        assertEquals(Outcome.CHANGED, row.getOutcome());
        assertNull(row.getSkipReason());
        assertEquals(Trigger.VIDEO_READY, row.getTrigger());
        assertEquals(SwitchCode.T3, row.getSwitchCode());
        assertEquals(ActorType.SYSTEM, row.getActorType());
        assertEquals(Source.SYSTEM, row.getSource(), "the legacy column is still filled for its readers");
        assertEquals("editor-1", row.getChangedByUserId());
        assertEquals("asset-1", row.getAssetId());
        assertEquals("v-3", row.getVersionId());
        assertEquals(3, row.getVersionNumber());
        assertEquals("autoSubmitRevisedVersions", row.getReason());
        assertEquals(NOW, row.getCreatedAt());
        assertNull(row.getEventKey(), "dedup keys are for skip rows only — a CAS already makes a change happen once");
    }

    @Test
    void aChangeWithoutTaskOrTargetIsAProgrammingErrorAndThrows() {
        assertThrows(IllegalArgumentException.class, () -> recorder.changed(t3Ready().to(null).build()));
        assertThrows(IllegalArgumentException.class, () -> recorder.changed(t3Ready().taskId(null).build()));
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void missingTriggerAndActorAreFilledInNotLeftBlank() {
        recorder.changed(TaskStatusChange.builder().taskId("task-1").from("A").to("B").actorUserId("u-1").build());
        TaskStatusHistory row = saved();
        assertEquals(Trigger.OTHER, row.getTrigger());
        assertEquals(ActorType.USER, row.getActorType());
        assertEquals(Source.INTERNAL, row.getSource());
    }

    @Test
    void theLegacySourceFollowsTheActor() {
        assertEquals(Source.GUEST, TaskStatusRecorder.sourceFor(ActorType.CLIENT));
        assertEquals(Source.SYSTEM, TaskStatusRecorder.sourceFor(ActorType.SYSTEM));
        assertEquals(Source.INTERNAL, TaskStatusRecorder.sourceFor(ActorType.USER));
        assertEquals(Source.INTERNAL, TaskStatusRecorder.sourceFor(ActorType.AI));

        recorder.changed(TaskStatusChange.builder().taskId("task-1").from("A5").to("A6").guestSessionId("g-1")
                .actorName("Client").actorEmail("client@example.com").build());
        TaskStatusHistory row = saved();
        assertEquals(ActorType.CLIENT, row.getActorType());
        assertEquals(Source.GUEST, row.getSource());
        assertEquals("Client", row.getActorName());
        assertEquals("client@example.com", row.getActorEmail());
        assertEquals("g-1", row.getChangedByGuestSessionId());
    }

    @Test
    void manyChangesAreSavedTogetherWithOneFlush() {
        List<TaskStatusHistory> rows = recorder.changedAll(List.of(
                TaskStatusChange.builder().taskId("task-1").to("A1").trigger(Trigger.ROLLOVER).build(),
                TaskStatusChange.builder().taskId("task-2").to("A2").trigger(Trigger.ROLLOVER).build()));

        assertEquals(2, rows.size());
        assertEquals(Outcome.CHANGED, rows.get(1).getOutcome());
        assertEquals("A2", rows.get(1).getToStatus());
        assertEquals(Trigger.ROLLOVER, rows.get(1).getTrigger());
        verify(repository).saveAll(anyList());
        verify(repository, times(1)).flush();
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aBatchWithOneBadChangeWritesNothing() {
        assertThrows(IllegalArgumentException.class, () -> recorder.changedAll(List.of(
                TaskStatusChange.builder().taskId("task-1").to("A1").build(),
                TaskStatusChange.builder().taskId("task-2").build())));
        verify(repository, never()).saveAll(anyList());
        assertTrue(recorder.changedAll(List.of()).isEmpty());
    }

    @Test
    void aSkipIsARowWithItsReasonAndNamespacedEventKey() {
        assertTrue(recorder.skipped(t3Ready().build(), SkipReason.SWITCH_OFF));

        MapSqlParameterSource row = skipRow();
        assertEquals("task-1", row.getValue("taskId"));
        assertEquals("A3", row.getValue("fromStatus"));
        assertEquals("A4", row.getValue("toStatus"), "a skip row names where the automation meant to go");
        assertEquals("SWITCH_OFF", row.getValue("skipReason"));
        assertEquals("VIDEO_READY", row.getValue("trigger"));
        assertEquals("T3", row.getValue("switchCode"));
        assertEquals("SYSTEM", row.getValue("actorType"));
        assertEquals("SYSTEM", row.getValue("source"));
        assertEquals("editor-1", row.getValue("changedByUserId"));
        assertEquals("autoSubmitRevisedVersions", row.getValue("reason"));
        assertEquals("asset-1", row.getValue("assetId"));
        assertEquals("v-3", row.getValue("versionId"));
        assertEquals(3, row.getValue("versionNumber"));
        assertEquals(NOW, row.getValue("createdAt"));
        assertEquals("T3:v-3", row.getValue("eventKey"));
        // Never through JPA: a failed JPA write inside the caller's transaction marks it rollback-only.
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void theSameEventIsSkippedOnlyOnce() {
        // R8: the statement's ON CONFLICT DO NOTHING (V67's unique index on task + event key) wrote no row.
        when(jdbc.update(eq(TaskStatusRecorder.INSERT_SKIP_SQL), any(MapSqlParameterSource.class))).thenReturn(0);

        assertFalse(recorder.skipped(t3Ready().build(), SkipReason.SWITCH_OFF), "R8: a replayed READY adds no second row");
    }

    @Test
    void aSkipWithoutAnEventKeyIsNeverDeduplicated() {
        assertTrue(recorder.skipped(t3Ready().eventKey(null).build(), SkipReason.LOST_OPTIMISTIC_LOCK));
        assertNull(skipRow().getValue("eventKey"));
    }

    @Test
    void aSkipByAClientCarriesTheirIdentity() {
        assertTrue(recorder.skipped(TaskStatusChange.builder().taskId("task-1").from("A5").to("A6").guestSessionId("g-1")
                .actorName("Client").actorEmail("client@example.com").build(), SkipReason.SWITCH_OFF));

        MapSqlParameterSource row = skipRow();
        assertEquals("CLIENT", row.getValue("actorType"));
        assertEquals("GUEST", row.getValue("source"));
        assertEquals("g-1", row.getValue("guestSessionId"));
        assertEquals("Client", row.getValue("actorName"));
        assertEquals("client@example.com", row.getValue("actorEmail"));
        assertEquals("OTHER", row.getValue("trigger"));
        assertNull(row.getValue("switchCode"));
    }

    @Test
    void theEventKeyIsScopedBySwitchSoTwoAutomationsCanSkipTheSameEvent() {
        assertEquals("ALWAYS_ON:v-3", TaskStatusRecorder.eventKey(t3Ready().switchCode(SwitchCode.ALWAYS_ON).build()));
        assertEquals("-:v-3", TaskStatusRecorder.eventKey(t3Ready().switchCode(null).build()));
        assertNull(TaskStatusRecorder.eventKey(t3Ready().eventKey(" ").build()));
    }

    @Test
    void aSkipNeverThrowsIntoTheCallersAction() {
        when(jdbc.update(eq(TaskStatusRecorder.INSERT_SKIP_SQL), any(MapSqlParameterSource.class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        assertFalse(recorder.skipped(t3Ready().build(), SkipReason.LOST_OPTIMISTIC_LOCK));
        assertFalse(recorder.skipped(t3Ready().to(null).build(), SkipReason.SWITCH_OFF));
        assertFalse(recorder.skipped(null, SkipReason.SWITCH_OFF));
        assertFalse(recorder.skipped(t3Ready().build(), null));
    }

    /**
     * Inside the caller's transaction a failed statement is rolled back to its own savepoint, so Postgres does not
     * abort the caller's transaction and the caller still commits its main action.
     */
    @Test
    void aFailedSkipInsideATransactionRollsBackOnlyToItsOwnSavepoint() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Savepoint savepoint = mock(Savepoint.class);
        JdbcTemplate plain = mock(JdbcTemplate.class);
        when(jdbc.getJdbcTemplate()).thenReturn(plain);
        when(plain.getDataSource()).thenReturn(dataSource);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.setSavepoint()).thenReturn(savepoint);
        when(jdbc.update(eq(TaskStatusRecorder.INSERT_SKIP_SQL), any(MapSqlParameterSource.class)))
                .thenThrow(new DataAccessResourceFailureException("statement failed"))
                .thenReturn(1);

        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertFalse(recorder.skipped(t3Ready().build(), SkipReason.NOT_PERMITTED));
            verify(connection).rollback(savepoint);
            verify(connection, never()).releaseSavepoint(any());

            assertTrue(recorder.skipped(t3Ready().build(), SkipReason.NOT_PERMITTED));
            verify(connection).releaseSavepoint(savepoint);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
}
