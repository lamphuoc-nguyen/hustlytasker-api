package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec v2 §9.6 D2 / §13 / AC23-AC24 / AC26 (W2): task detail and list items carry {@code overdue} (computed on read from the
 * due instant, also true for Quá hạn) and {@code deadlinePassed} (the FE's "set a new deadline?" prompt).
 */
class TaskResponseOverdueTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 15, 0);

    private static Task task(String status, LocalDateTime deadline) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(status).deadline(deadline).build();
    }

    @Test
    void aReviewTaskPastItsDeadlineIsFlaggedButKeepsItsStatusAndPendingPay_AC23() {
        Task a2 = task(TaskStatusCatalog.REVIEW_A2, NOW.minusHours(2));
        TaskResponse detail = TaskResponse.fromEntity(a2, NOW, true);
        assertTrue(detail.isOverdue());
        assertTrue(detail.isDeadlinePassed());
        assertTrue(detail.getPendingPay(), "R10: the flag is not a status — pay unchanged");
        assertTrue(TaskListItemResponse.fromEntity(a2, NOW, true).isOverdue());
    }

    @Test
    void quaHanIsAlwaysOverdue() {
        Task overdue = task(TaskStatusCatalog.OVERDUE, NOW.minusDays(1));
        assertTrue(TaskResponse.fromEntity(overdue, NOW, false).isOverdue());
        assertTrue(TaskListItemResponse.fromEntity(overdue, NOW, false).isOverdue());
    }

    @Test
    void switchC3OffShowsNoComputedFlag_AC27() {
        Task a3 = task(TaskStatusCatalog.REVIEW_A3, NOW.minusDays(1));
        TaskResponse detail = TaskResponse.fromEntity(a3, NOW, false);
        assertFalse(detail.isOverdue());
        assertTrue(detail.isDeadlinePassed(), "a fact, not the switch's doing");
        assertFalse(TaskListItemResponse.fromEntity(a3, NOW, false).isOverdue());
    }

    @Test
    void anAllDayDeadlineOfTodayIsNotLateYet() {
        // V103: an all-day Vietnam deadline of 5 Oct is stored as 23:59:59 Vietnam = 16:59:59 UTC; NOW is 15:00 UTC.
        Task today = task(TaskStatusCatalog.REVIEW_A2, LocalDate.of(2026, 10, 5).atTime(16, 59, 59));
        today.setDeadlineAllDay(true);
        today.setDeadlineTimeZone("Asia/Ho_Chi_Minh");
        assertFalse(TaskResponse.fromEntity(today, NOW, true).isOverdue());
        assertTrue(TaskResponse.fromEntity(today, NOW, true).isDeadlineAllDay());
        assertEquals(LocalDate.of(2026, 10, 5), TaskResponse.fromEntity(today, NOW, true).getDeadlineDate());
        assertEquals(java.time.Instant.parse("2026-10-05T16:59:59Z"), TaskResponse.fromEntity(today, NOW, true).getDeadline());
        assertFalse(TaskResponse.fromEntity(today, NOW, true).isDeadlinePassed());
        assertTrue(TaskResponse.fromEntity(today, NOW.plusDays(1), true).isOverdue());
    }

    @Test
    void theQueueAndClosedTasksAreNeverOverdueButStillSayTheirDeadlinePassed() {
        for (String status : new String[]{TaskStatusCatalog.WAITING_FOR_ASSIGN, TaskStatusCatalog.COMPLETED,
                TaskStatusCatalog.CANCELLED}) {
            TaskResponse res = TaskResponse.fromEntity(task(status, NOW.minusDays(1)), NOW, true);
            assertFalse(res.isOverdue(), status);
            assertTrue(res.isDeadlinePassed(), status);
        }
    }

    /**
     * The switch-less factories cannot read a workspace's C3, so they assume its default — OFF since V70 (owner decision
     * 2026-10-04): only the status Quá hạn is flagged. Paths that know the workspace re-apply the flag (TaskDeadlineFlags).
     */
    @Test
    void theSwitchlessFactoriesAssumeC3OffTheDefault() {
        LocalDateTime longAgo = LocalDateTime.of(2020, 1, 1, 10, 0);
        TaskResponse a2 = TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, longAgo));
        assertFalse(a2.isOverdue());
        assertTrue(a2.isDeadlinePassed());
        assertFalse(TaskListItemResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, longAgo)).isOverdue());
        assertTrue(TaskResponse.fromEntity(task(TaskStatusCatalog.OVERDUE, longAgo)).isOverdue());
        assertTrue(TaskListItemResponse.fromEntity(task(TaskStatusCatalog.OVERDUE, longAgo)).isOverdue());
    }

    @Test
    void aTaskMovedBackToProductionWithAPastDeadlineAsksForANewOne_AC26() {
        // The cron has not flipped it yet: still overdue (it will be Quá hạn at the next hourly run) and deadlinePassed.
        TaskResponse res = TaskResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(3)), NOW, true);
        assertTrue(res.isDeadlinePassed());
        assertTrue(res.isOverdue());
        assertFalse(TaskResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, null), NOW, true).isDeadlinePassed());
    }
}
