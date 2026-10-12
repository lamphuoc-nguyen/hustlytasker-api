package xyz.hustlytasker.review.scheduler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import xyz.hustlytasker.common.scheduling.ScheduledJobLock;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService;
import xyz.hustlytasker.review.service.ClientFeedbackReopenService.Window;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2's minute sweep: locked across instances, each due window fired on its own, one failure never stops the rest. */
@ExtendWith(MockitoExtension.class)
class ClientFeedbackReopenJobTest {

    @Mock private ClientFeedbackReopenService reopenService;
    @Mock private ScheduledJobLock scheduledJobLock;

    @InjectMocks
    private ClientFeedbackReopenJob job;

    private static Window window(String taskId) {
        return new Window(taskId, "ws", "c-" + taskId, LocalDateTime.of(2026, 10, 4, 7, 0), "a", "v");
    }

    @Test
    void theSweepRunsUnderTheClusterLock() {
        job.reopenQuietFeedback();

        verify(scheduledJobLock).runExclusive(eq(ClientFeedbackReopenJob.LOCK_NAME), any());
        // The lock decided not to run it (mock): nothing was read.
        verify(reopenService, never()).dueWindows(org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void everyDueWindowIsFiredAndOneFailureDoesNotStopTheRest() {
        Window first = window("t1");
        Window broken = window("t2");
        Window last = window("t3");
        when(reopenService.dueWindows(ClientFeedbackReopenJob.BATCH)).thenReturn(List.of(first, broken, last));
        when(reopenService.reopen(any())).thenAnswer(inv -> {
            if (broken.equals(inv.getArgument(0))) {
                throw new IllegalStateException("db hiccup");
            }
            return true;
        });

        job.sweep();

        verify(reopenService).reopen(first);
        verify(reopenService).reopen(broken);
        verify(reopenService).reopen(last);
    }
}
