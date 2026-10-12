package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.tenant.service.AutomationSwitches;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Spec v2 §9.6/§13 + AC27 (W2): the read paths put the workspace's real C3 into the overdue flag; the DTO alone assumes on.
 */
class TaskDeadlineFlagsTest {

    /** The server zone in production (TZ=UTC). NOW is Vietnam wall time — the frame deadlines are stored in. */
    private static final ZoneId ZONE = ZoneId.of("UTC");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 15, 0);

    private AutomationSwitches switches;
    private TaskDeadlineFlags flags;

    @BeforeEach
    void setUp() {
        switches = mock(AutomationSwitches.class);
        flags = new TaskDeadlineFlags(switches, Clock.fixed(NOW.atZone(TaskDeadlines.ZONE).toInstant(), ZONE));
    }

    private static Task task(String status, LocalDateTime deadline) {
        return Task.builder().id("t-" + status).title("T").workspaceId("ws-1").status(status).deadline(deadline).build();
    }

    @Test
    void c3OffClearsTheComputedFlagOfAReviewTask_AC27() {
        when(switches.c3("ws-1")).thenReturn(false);
        // fromEntity alone assumes C3 on.
        TaskResponse res = TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, NOW.minusDays(1)), NOW, true);
        assertTrue(res.isOverdue());

        flags.apply(res);

        assertFalse(res.isOverdue());
        assertTrue(res.isDeadlinePassed());
    }

    @Test
    void c3OnKeepsIt_AC23() {
        when(switches.c3("ws-1")).thenReturn(true);
        TaskResponse res = flags.apply(TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A3, NOW.minusDays(1)), NOW, false));
        assertTrue(res.isOverdue());
    }

    @Test
    void aListReadsTheSwitchOnceAndOnlyWhenSomethingCouldBeFlagged() {
        when(switches.c3("ws-1")).thenReturn(false);
        Page<TaskListItemResponse> page = new PageImpl<>(List.of(
                TaskListItemResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, NOW.minusDays(1)), NOW, true),
                TaskListItemResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, NOW.minusHours(1)), NOW, true),
                TaskListItemResponse.fromEntity(task(TaskStatusCatalog.OVERDUE, NOW.minusDays(2)), NOW, true)));

        flags.apply("ws-1", page);

        verify(switches, times(1)).c3("ws-1");
        assertFalse(page.getContent().get(0).isOverdue());
        assertFalse(page.getContent().get(1).isOverdue());
        assertTrue(page.getContent().get(2).isOverdue(), "Quá hạn is a status, not the switch's doing");

        Page<TaskListItemResponse> nothingLate = new PageImpl<>(List.of(
                TaskListItemResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, NOW.plusDays(1)), NOW, true),
                TaskListItemResponse.fromEntity(task(TaskStatusCatalog.OVERDUE, NOW.minusDays(2)), NOW, true)));
        flags.apply("ws-2", nothingLate);
        verify(switches, never()).c3("ws-2");
        verify(switches, times(1)).c3(anyString());
    }

    /**
     * Deadlines are Vietnam wall time, the server runs UTC (decision: "a date-only deadline is overdue only after the end of
     * that day"). With a UTC clock reading 18:30 in Vietnam (11:30 UTC), an 18:00 deadline is past; with the server's own
     * wall time it would only pass at 01:00 the next night.
     */
    @Test
    void theFlagIsReadInVietnamTimeOnAUtcServer() {
        when(switches.c3("ws-1")).thenReturn(true);
        LocalDateTime six = LocalDateTime.of(2026, 10, 5, 18, 0);
        TaskDeadlineFlags at = new TaskDeadlineFlags(switches,
                Clock.fixed(six.plusMinutes(30).atZone(TaskDeadlines.ZONE).toInstant(), ZONE));

        TaskResponse late = at.apply(TaskResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, six), NOW, true));
        assertTrue(late.isOverdue());
        assertTrue(late.isDeadlinePassed());

        // A date-only deadline (00:00:00) is due at 23:59:59 of that day, Vietnam time — not at 06:59:59 the next morning.
        LocalDateTime today = LocalDateTime.of(2026, 10, 5, 0, 0);
        TaskDeadlineFlags lateEvening = new TaskDeadlineFlags(switches,
                Clock.fixed(LocalDateTime.of(2026, 10, 5, 23, 59, 30).atZone(TaskDeadlines.ZONE).toInstant(), ZONE));
        TaskDeadlineFlags justAfter = new TaskDeadlineFlags(switches,
                Clock.fixed(LocalDateTime.of(2026, 10, 6, 0, 0, 1).atZone(TaskDeadlines.ZONE).toInstant(), ZONE));
        assertFalse(lateEvening.apply(TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, today), NOW, true)).isOverdue());
        assertTrue(justAfter.apply(TaskResponse.fromEntity(task(TaskStatusCatalog.REVIEW_A2, today), NOW, true)).isOverdue());
    }
}
