package xyz.hustlytasker.task.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskStatusHistory;
import xyz.hustlytasker.task.repository.TaskDeadlineSweepRepository;
import xyz.hustlytasker.task.repository.TaskDeadlineSweepRepository.Kind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.task.util.TaskStatusChange;
import xyz.hustlytasker.task.util.TaskStatusRecorder;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §9.6 (W2) — each rule of the deadline sweep on its own: D1/E2 (AC5), C3 off (AC27), D2 (AC23/AC24), the 24h/1h
 * reminders (AC25), R7 (lost CAS), R8 (claimed once per deadline) and §15 (one bad task does not stop the sweep).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskDeadlineSchedulerTest {

    /** V103: deadlines and "now" are UTC wall times. 15:00 UTC = 22:00 in Vietnam. */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 15, 0);
    /** An all-day Vietnam deadline of today: 23:59:59 in Vietnam = 16:59:59 UTC — still ahead of NOW. */
    private static final LocalDateTime END_OF_TODAY_VN = LocalDateTime.of(2026, 10, 5, 16, 59, 59);

    @Mock private TaskRepository taskRepository;
    @Mock private TaskDeadlineSweepRepository sweepRepository;
    @Mock private TaskStatusRecorder taskStatusRecorder;
    @Mock private TaskDeadlineNotifier notifier;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private ScheduledJobLock scheduledJobLock;
    @Mock private Clock clock;

    @InjectMocks
    private TaskDeadlineScheduler scheduler;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(sweepRepository.findProductionPastDeadline(any(), any(), anyBoolean())).thenReturn(List.of());
        when(sweepRepository.findReviewPastDeadline(any(), any(), anyBoolean())).thenReturn(List.of());
        when(sweepRepository.findReminderCandidates(any(), any(), any(), any())).thenReturn(List.of());
        // A clock in Vietnam (a developer's machine): NOW is still read as UTC (TaskDeadlines.now).
        when(clock.instant()).thenReturn(NOW.toInstant(java.time.ZoneOffset.UTC));
        when(clock.getZone()).thenReturn(TaskDeadlines.ZONE);
        when(clock.withZone(any())).thenAnswer(inv -> Clock.fixed(NOW.toInstant(java.time.ZoneOffset.UTC), inv.getArgument(0)));
    }

    private static Task task(String id, String status, LocalDateTime deadline) {
        return Task.builder().id(id).title("Task " + id).workspaceId("ws-1").status(status).deadline(deadline)
                .assigneeId("editor-1").assignedById("boss").isArchived(false).version(3).build();
    }

    private void production(boolean c3, Task... tasks) {
        when(sweepRepository.findProductionPastDeadline(TaskStatusCatalog.OVERDUE_ELIGIBLE, NOW, c3)).thenReturn(List.of(tasks));
    }

    // ============================================================== D1 / E2

    @Test
    void anAssignedTaskPastItsDeadlineTurnsOverdueAndEditorAndManagerAreTold_AC5_E2() {
        Task t = task("t1", TaskStatusCatalog.ASSIGNED, NOW.minusHours(2));
        production(true, t);
        when(taskRepository.casUpdateStatus("t1", TaskStatusCatalog.OVERDUE, t.getDeadline(), false, null, 3)).thenReturn(1);
        when(sweepRepository.claim("t1", Kind.OVERDUE_D1, t.getDeadline(), TaskDeadlineSweepRepository.TASK_LEVEL))
                .thenReturn(true);

        scheduler.sweepOverdue(NOW);

        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        assertEquals(TaskStatusCatalog.ASSIGNED, row.getValue().from());
        assertEquals(TaskStatusCatalog.OVERDUE, row.getValue().to());
        assertEquals(TaskStatusHistory.Trigger.CRON_DEADLINE, row.getValue().trigger());
        assertEquals(TaskStatusHistory.SwitchCode.C3, row.getValue().switchCode());
        assertEquals(TaskStatusHistory.ActorType.SYSTEM, row.getValue().actorType());
        assertEquals(TaskDeadlineScheduler.REASON_E2, row.getValue().reason());
        verify(notifier).productionOverdue(t, TaskStatusCatalog.ASSIGNED);
    }

    @Test
    void anInProgressTaskIsD1() {
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.minusMinutes(1));
        production(true, t);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(sweepRepository.claim(anyString(), eq(Kind.OVERDUE_D1), any(), anyString())).thenReturn(true);

        scheduler.sweepOverdue(NOW);

        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).changed(row.capture());
        assertEquals(TaskDeadlineScheduler.REASON_D1, row.getValue().reason());
        verify(notifier).productionOverdue(t, TaskStatusCatalog.IN_PROGRESS);
    }

    @Test
    void aDeadlineAlreadyNotifiedMovesAgainButIsNotAnnouncedTwice_R8() {
        // e.g. the manager moved a Quá hạn task back to Đang thực hiện without a new deadline (§9.6).
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.minusDays(1));
        production(true, t);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(sweepRepository.claim(anyString(), eq(Kind.OVERDUE_D1), any(), anyString())).thenReturn(false);

        scheduler.sweepOverdue(NOW);

        verify(taskStatusRecorder).changed(any());
        verify(notifier, never()).productionOverdue(any(), any());
    }

    @Test
    void aLostCasIsASkipRowAndNothingElse_R7() {
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(1));
        production(true, t);
        when(taskRepository.casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(0);

        scheduler.sweepOverdue(NOW);

        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).skipped(row.capture(), eq(TaskStatusHistory.SkipReason.LOST_OPTIMISTIC_LOCK));
        assertEquals("deadline:" + t.getDeadline(), row.getValue().eventKey());
        verify(taskStatusRecorder, never()).changed(any());
        verify(sweepRepository, never()).claim(anyString(), any(), any(), anyString());
        verify(notifier, never()).productionOverdue(any(), any());
    }

    @Test
    void anAllDayDeadlineOfTodayIsNotOverdueBeforeTheEndOfTheDay() {
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, END_OF_TODAY_VN);
        production(true, t); // a stale finder row: the due instant is re-checked before any write

        scheduler.sweepOverdue(NOW);

        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
    }

    @Test
    void oneBrokenTaskDoesNotStopTheSweep_S15() {
        Task broken = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(1));
        Task fine = task("t2", TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(1));
        production(true, broken, fine);
        when(taskRepository.casUpdateStatus(eq("t1"), anyString(), any(), anyBoolean(), any(), anyInt()))
                .thenThrow(new IllegalStateException("boom"));
        when(taskRepository.casUpdateStatus(eq("t2"), anyString(), any(), anyBoolean(), any(), anyInt())).thenReturn(1);
        when(sweepRepository.claim(eq("t2"), eq(Kind.OVERDUE_D1), any(), anyString())).thenReturn(true);

        scheduler.sweepOverdue(NOW);

        verify(notifier).productionOverdue(fine, TaskStatusCatalog.IN_PROGRESS);
    }

    // ============================================================== C3 off

    @Test
    void c3OffMovesNothingTellsNobodyAndRecordsOneSkip_AC27() {
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(1));
        production(false, t);
        when(sweepRepository.claim("t1", Kind.C3_OFF, t.getDeadline(), TaskDeadlineSweepRepository.TASK_LEVEL))
                .thenReturn(true, false);

        scheduler.sweepOverdue(NOW);
        scheduler.sweepOverdue(NOW); // the second run finds the mark: no second skip row

        ArgumentCaptor<TaskStatusChange> row = ArgumentCaptor.forClass(TaskStatusChange.class);
        verify(taskStatusRecorder).skipped(row.capture(), eq(TaskStatusHistory.SkipReason.SWITCH_OFF));
        assertEquals(TaskStatusHistory.SwitchCode.C3, row.getValue().switchCode());
        assertEquals(TaskStatusCatalog.OVERDUE, row.getValue().to());
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(notifier, never()).productionOverdue(any(), any());
    }

    /**
     * C3 off, review group (§7.1): D2 would only tell someone, so no history row — but the deadline gets its C3_OFF_REVIEW
     * mark, which keeps it from being announced once C3 is back on (no retroactive effect).
     */
    @Test
    void c3OffMarksAReviewTaskPastItsDeadlineWithoutARowOrANotice_AC27() {
        Task a2 = task("t1", TaskStatusCatalog.REVIEW_A2, NOW.minusHours(1));
        when(sweepRepository.findReviewPastDeadline(TaskStatusCatalog.REVIEW_GROUP, NOW, false)).thenReturn(List.of(a2));

        scheduler.sweepOverdue(NOW);

        verify(sweepRepository).claim("t1", Kind.C3_OFF_REVIEW, a2.getDeadline(), TaskDeadlineSweepRepository.TASK_LEVEL);
        verify(taskStatusRecorder, never()).skipped(any(), any());
        verify(taskStatusRecorder, never()).changed(any());
        verify(notifier, never()).reviewOverdue(any());
    }

    // ============================================================== D2

    @Test
    void aReviewTaskPastItsDeadlineIsAnnouncedNotMoved_AC23() {
        Task a2 = task("t1", TaskStatusCatalog.REVIEW_A2, NOW.minusHours(1));
        when(sweepRepository.findReviewPastDeadline(TaskStatusCatalog.REVIEW_GROUP, NOW, true)).thenReturn(List.of(a2));
        when(sweepRepository.claimIfStill("t1", Kind.OVERDUE_D2, a2.getDeadline(), TaskDeadlineSweepRepository.TASK_LEVEL,
                TaskStatusCatalog.REVIEW_GROUP)).thenReturn(true, false);

        scheduler.sweepOverdue(NOW);
        scheduler.sweepOverdue(NOW);

        verify(notifier).reviewOverdue(a2); // once
        verify(taskRepository, never()).casUpdateStatus(anyString(), anyString(), any(), anyBoolean(), any(), anyInt());
        verify(taskStatusRecorder, never()).changed(any());
    }

    @Test
    void aReviewTaskDueLaterTodayIsNotAnnouncedYet() {
        Task a3 = task("t1", TaskStatusCatalog.REVIEW_A3, END_OF_TODAY_VN);
        when(sweepRepository.findReviewPastDeadline(any(), any(), eq(true))).thenReturn(List.of(a3));

        scheduler.sweepOverdue(NOW);

        verify(sweepRepository, never()).claimIfStill(anyString(), any(), any(), anyString(), any());
        verify(notifier, never()).reviewOverdue(any());
    }

    // ============================================================== reminders

    @Test
    void theEarlyAndTheLateReminderEachGoOutOnce_AC25() {
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, NOW.plusHours(23));
        when(sweepRepository.findReminderCandidates(any(), any(), any(), eq(Kind.REMIND_24H))).thenReturn(List.of(t));
        when(sweepRepository.claimIfStill("t1", Kind.REMIND_24H, t.getDeadline(), "editor-1",
                TaskStatusCatalog.OVERDUE_ELIGIBLE)).thenReturn(true, false);

        scheduler.sweepReminders(NOW);
        scheduler.sweepReminders(NOW.plusMinutes(5));

        verify(notifier).reminder(t, TaskDeadlines.Reminder.EARLY);

        Task soon = task("t2", TaskStatusCatalog.ASSIGNED, NOW.plusMinutes(40));
        when(sweepRepository.findReminderCandidates(any(), any(), any(), eq(Kind.REMIND_1H))).thenReturn(List.of(soon));
        when(sweepRepository.claimIfStill("t2", Kind.REMIND_1H, soon.getDeadline(), "editor-1",
                TaskStatusCatalog.OVERDUE_ELIGIBLE)).thenReturn(true);

        scheduler.sweepReminders(NOW);

        verify(notifier).reminder(soon, TaskDeadlines.Reminder.LATE);
    }

    @Test
    void theReminderQueriesAreTheExactWindows_theColumnIsTheDueMoment() {
        scheduler.sweepReminders(NOW);

        verify(sweepRepository).findReminderCandidates(TaskStatusCatalog.OVERDUE_ELIGIBLE,
                NOW, NOW.plusHours(1), Kind.REMIND_1H);
        verify(sweepRepository).findReminderCandidates(TaskStatusCatalog.OVERDUE_ELIGIBLE,
                NOW.plusHours(1), NOW.plusHours(24), Kind.REMIND_24H);
    }

    @Test
    void aCandidateOutsideItsWindowIsNotClaimed() {
        // A stale 1h row: an all-day deadline of today, due 23:59:59 Vietnam — 2 hours away: not the late reminder.
        Task t = task("t1", TaskStatusCatalog.IN_PROGRESS, END_OF_TODAY_VN);
        when(sweepRepository.findReminderCandidates(any(), any(), any(), eq(Kind.REMIND_1H))).thenReturn(List.of(t));

        scheduler.sweepReminders(NOW);

        verify(sweepRepository, never()).claimIfStill(anyString(), eq(Kind.REMIND_1H), any(), anyString(), any());
        verify(notifier, never()).reminder(any(), any());
    }

    // ============================================================== cadence + lock

    @Test
    void bothJobsRunUnderTheirOwnLock() {
        doAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            return true;
        }).when(scheduledJobLock).runExclusive(anyString(), any());

        scheduler.checkOverdueTasks();
        scheduler.sendDeadlineReminders();

        verify(scheduledJobLock).runExclusive(eq(TaskDeadlineScheduler.LOCK_OVERDUE_SWEEP), any());
        verify(scheduledJobLock).runExclusive(eq(TaskDeadlineScheduler.LOCK_REMINDER_SWEEP), any());
        verify(sweepRepository).findReviewPastDeadline(TaskStatusCatalog.REVIEW_GROUP, NOW, true);
        verify(sweepRepository).findReminderCandidates(any(), any(), any(), eq(Kind.REMIND_24H));
    }

    /**
     * V103: deadlines are UTC moments, and the scheduled entry points read "now" in UTC whatever the clock's zone (the clock
     * above is a Vietnam clock whose instant is 15:00 UTC = 22:00 in Vietnam). A Vietnam "now" would pass 22:00 and
     * flip/announce everything 7 hours late.
     */
    @Test
    void theScheduledRunsReadNowInUtcWhateverTheServerZone() {
        doAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            return true;
        }).when(scheduledJobLock).runExclusive(anyString(), any());

        scheduler.checkOverdueTasks();
        scheduler.sendDeadlineReminders();

        verify(sweepRepository).findProductionPastDeadline(TaskStatusCatalog.OVERDUE_ELIGIBLE, NOW, true);
        verify(sweepRepository).findReminderCandidates(TaskStatusCatalog.OVERDUE_ELIGIBLE,
                NOW, NOW.plusHours(1), Kind.REMIND_1H);
    }

    @Test
    void aRunHeldByAnotherInstanceDoesNothing() {
        when(scheduledJobLock.runExclusive(anyString(), any())).thenReturn(false);

        scheduler.checkOverdueTasks();

        verify(sweepRepository, never()).findReviewPastDeadline(any(), any(), anyBoolean());
    }
}
