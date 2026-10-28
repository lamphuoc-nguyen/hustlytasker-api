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
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    /** A clock in Vietnam (a developer's machine). NOW is UTC — the frame deadlines are stored in since V103. */
    private static final ZoneId ZONE = TaskDeadlines.ZONE;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 5, 15, 0);

    private AutomationSwitches switches;
    private TaskDeadlineFlags flags;

    @BeforeEach
    void setUp() {
        switches = mock(AutomationSwitches.class);
        flags = new TaskDeadlineFlags(switches, Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZONE));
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
     * V103: the flag compares the stored UTC moment with the UTC now, whatever the clock's zone. An 18:00 Vietnam deadline
     * (11:00 UTC) is past at 18:30 Vietnam; an all-day deadline is due at 23:59:59 of its day IN ITS OWN ZONE — a London one
     * is not late at 23:30 London (already the next morning in Vietnam), and is at 00:01.
     */
    @Test
    void theFlagComparesMoments_anAllDayDeadlineEndsInItsOwnZone() {
        when(switches.c3("ws-1")).thenReturn(true);
        LocalDateTime sixVn = LocalDateTime.of(2026, 10, 5, 11, 0);
        TaskDeadlineFlags at = new TaskDeadlineFlags(switches,
                Clock.fixed(LocalDateTime.of(2026, 10, 5, 18, 30).atZone(TaskDeadlines.ZONE).toInstant(), ZONE));
        TaskResponse late = at.apply(TaskResponse.fromEntity(task(TaskStatusCatalog.IN_PROGRESS, sixVn), NOW, true));
        assertTrue(late.isOverdue());
        assertTrue(late.isDeadlinePassed());

        ZoneId london = ZoneId.of("Europe/London");
        Task londonAllDay = task(TaskStatusCatalog.REVIEW_A2, null);
        TaskDeadlines.apply(londonAllDay, TaskDeadlines.parse(null, "2026-10-29", true, "Europe/London", ZONE));
        TaskDeadlineFlags at2330London = new TaskDeadlineFlags(switches,
                Clock.fixed(LocalDateTime.of(2026, 10, 29, 23, 30).atZone(london).toInstant(), ZONE));
        TaskDeadlineFlags at0001London = new TaskDeadlineFlags(switches,
                Clock.fixed(LocalDateTime.of(2026, 10, 30, 0, 1).atZone(london).toInstant(), ZONE));
        TaskResponse before = at2330London.apply(TaskResponse.fromEntity(londonAllDay, NOW, true));
        assertFalse(before.isOverdue());
        assertFalse(before.isDeadlinePassed());
        assertTrue(before.isDeadlineAllDay());
        assertEquals("Europe/London", before.getDeadlineTimeZone());
        assertEquals(java.time.LocalDate.of(2026, 10, 29), before.getDeadlineDate());
        assertEquals(java.time.Instant.parse("2026-10-29T23:59:59Z"), before.getDeadline());
        assertTrue(at0001London.apply(TaskResponse.fromEntity(londonAllDay, NOW, true)).isOverdue());
    }
}
