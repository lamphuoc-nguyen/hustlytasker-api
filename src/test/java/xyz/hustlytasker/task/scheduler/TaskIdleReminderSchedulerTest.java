package xyz.hustlytasker.task.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Candidate;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Claimed;
import xyz.hustlytasker.task.repository.TaskIdleReminderRepository.Rule;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §7.3 T5 (W5-B) — the sweep's own rules: only a reminder whose claim landed is sent (T5f, R8), a claim refused
 * because the switch went off between the scan and the write sends nothing (R12, T5h), one bad task does not stop the
 * sweep (§15), and the job runs under its ScheduledJobLock.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskIdleReminderSchedulerTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 8, 2);
    private static final LocalDateTime ENTERED = NOW.minusDays(2);

    @Mock private TaskIdleReminderRepository repository;
    @Mock private TaskIdleReminderNotifier notifier;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private ScheduledJobLock scheduledJobLock;
    @Mock private Clock clock;

    @InjectMocks
    private TaskIdleReminderScheduler scheduler;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    private static Claimed claimed(String taskId) {
        return new Claimed(taskId, "Clip " + taskId, TaskStatusCatalog.REVIEW_A2, "ws-1", "October", "editor-1", "boss",
                null, null, ENTERED, ENTERED, Rule.MANAGER_REVIEW, 1);
    }

    @Test
    void onlyClaimedRemindersAreSent_aRefusedClaimSendsNothing_R8_R12() {
        when(repository.findDue(NOW, TaskIdleReminderScheduler.BATCH)).thenReturn(List.of(
                new Candidate("t1", ENTERED), new Candidate("t2", ENTERED), new Candidate("t3", ENTERED)));
        when(repository.claim("t1", ENTERED, NOW)).thenReturn(Optional.of(claimed("t1")));
        // t2: T5 (or its sub-item) turned off, or the task moved, between the scan and the write — the claim refuses.
        when(repository.claim("t2", ENTERED, NOW)).thenReturn(Optional.empty());
        when(repository.claim("t3", ENTERED, NOW)).thenReturn(Optional.of(claimed("t3")));

        assertEquals(2, scheduler.sweep(NOW));

        verify(notifier).remind(claimed("t1"), NOW);
        verify(notifier).remind(claimed("t3"), NOW);
        verify(notifier, never()).remind(eq(claimed("t2")), any());
    }

    @Test
    void oneFailingTaskDoesNotStopTheSweep_section15() {
        when(repository.findDue(NOW, TaskIdleReminderScheduler.BATCH)).thenReturn(List.of(
                new Candidate("t1", ENTERED), new Candidate("t2", ENTERED)));
        when(repository.claim("t1", ENTERED, NOW)).thenThrow(new RuntimeException("deadlock"));
        when(repository.claim("t2", ENTERED, NOW)).thenReturn(Optional.of(claimed("t2")));

        assertEquals(1, scheduler.sweep(NOW));

        verify(notifier).remind(claimed("t2"), NOW);
    }

    @Test
    void nothingDueNothingSent() {
        when(repository.findDue(any(), anyInt())).thenReturn(List.of());

        assertEquals(0, scheduler.sweep(NOW));

        verifyNoInteractions(notifier);
        verify(repository, never()).claim(any(), any(), any());
    }

    @Test
    void theScheduledEntryPointRunsUnderItsLock() {
        when(clock.withZone(any())).thenReturn(Clock.systemDefaultZone());
        doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return true;
        }).when(scheduledJobLock).runExclusive(eq(TaskIdleReminderScheduler.LOCK_IDLE_SWEEP), any());
        when(repository.findDue(any(), anyInt())).thenReturn(List.of());

        scheduler.remindIdleTasks();

        verify(scheduledJobLock).runExclusive(eq(TaskIdleReminderScheduler.LOCK_IDLE_SWEEP), any());
        verify(repository).findDue(any(), eq(TaskIdleReminderScheduler.BATCH));
    }
}
