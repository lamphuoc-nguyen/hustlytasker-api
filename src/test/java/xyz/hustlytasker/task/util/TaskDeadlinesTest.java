package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec v2 §9.6 (W2) — the one due-instant rule shared by the cron, the reminders, the overdue flag and the analytics.
 */
class TaskDeadlinesTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 5);
    private static final LocalDateTime DATE_ONLY = DAY.atStartOfDay();
    private static final LocalDateTime TIMED = DAY.atTime(18, 0);
    private static final Duration H24 = Duration.ofHours(24);

    /** Deadlines are stored as Vietnam wall time; "now" is read in that zone whatever the server's (prod: TZ=UTC). */
    @Test
    void nowIsVietnamWallTimeWhateverTheClocksZone() {
        Instant instant = Instant.parse("2026-10-05T11:00:00Z");
        assertEquals(LocalDateTime.of(2026, 10, 5, 18, 0), TaskDeadlines.now(Clock.fixed(instant, ZoneId.of("UTC"))));
        assertEquals(LocalDateTime.of(2026, 10, 5, 18, 0),
                TaskDeadlines.now(Clock.fixed(instant, ZoneId.of("America/New_York"))));
    }

    // N81: a UTC stamp (Task.completedAt) read as Vietnam wall time, across midnight too.
    @Test
    void toZoneReadsAUtcStampAsVietnamWallTime() {
        assertEquals(LocalDateTime.of(2026, 9, 10, 21, 0), TaskDeadlines.toZone(LocalDateTime.of(2026, 9, 10, 14, 0)));
        assertEquals(LocalDateTime.of(2026, 9, 11, 0, 0), TaskDeadlines.toZone(LocalDateTime.of(2026, 9, 10, 17, 0)));
        assertNull(TaskDeadlines.toZone(null));
    }

    @Test
    void aDateOnlyDeadlineIsDueAtTheEndOfThatDay() {
        assertTrue(TaskDeadlines.isDateOnly(DATE_ONLY));
        assertEquals(DAY.atTime(23, 59, 59), TaskDeadlines.dueAt(DATE_ONLY));
    }

    @Test
    void aDeadlineWithATimeIsDueAtThatTime() {
        assertFalse(TaskDeadlines.isDateOnly(TIMED));
        assertEquals(TIMED, TaskDeadlines.dueAt(TIMED));
        // One second past midnight is a real time, not "the whole day".
        LocalDateTime justAfterMidnight = DATE_ONLY.plusSeconds(1);
        assertEquals(justAfterMidnight, TaskDeadlines.dueAt(justAfterMidnight));
    }

    @Test
    void noDeadlineIsNeverDueNorPassed() {
        assertNull(TaskDeadlines.dueAt(null));
        assertFalse(TaskDeadlines.deadlinePassed(null, TIMED));
        assertNull(TaskDeadlines.reminderDue(null, TIMED, H24));
    }

    @Test
    void deadlinePassedIsStrictlyAfterTheDueInstant() {
        assertFalse(TaskDeadlines.deadlinePassed(TIMED, TIMED), "at the due instant it is not late yet");
        assertTrue(TaskDeadlines.deadlinePassed(TIMED, TIMED.plusSeconds(1)));
        // Date-only: all of that day is still on time.
        assertFalse(TaskDeadlines.deadlinePassed(DATE_ONLY, DAY.atTime(15, 0)));
        assertFalse(TaskDeadlines.deadlinePassed(DATE_ONLY, DAY.atTime(23, 59, 59)));
        assertTrue(TaskDeadlines.deadlinePassed(DATE_ONLY, DAY.plusDays(1).atStartOfDay()));
    }

    @Test
    void overdueIsTheStatusOrAPastDueTaskInProductionWithAnEditorOrInReview_C3On() {
        LocalDateTime late = TIMED.plusHours(1);
        for (String status : TaskStatusCatalog.OVERDUE_ELIGIBLE) {
            assertTrue(TaskDeadlines.isOverdue(status, TIMED, late, true), status);
            assertFalse(TaskDeadlines.isOverdue(status, TIMED, TIMED.minusHours(1), true), status);
        }
        for (String status : TaskStatusCatalog.REVIEW_GROUP) {
            assertTrue(TaskDeadlines.isOverdue(status, TIMED, late, true), "D2 flag: " + status);
        }
        // The queue (no editor), closed tasks and an unknown status are never late.
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.WAITING_FOR_ASSIGN, TIMED, late, true));
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.COMPLETED, TIMED, late, true));
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.CANCELLED, TIMED, late, true));
        assertFalse(TaskDeadlines.isOverdue("HIDDEN", TIMED, late, true));
        assertFalse(TaskDeadlines.isOverdue(null, TIMED, late, true));
    }

    @Test
    void quaHanIsOverdueWhateverTheSwitchAndDeadline() {
        assertTrue(TaskDeadlines.isOverdue(TaskStatusCatalog.OVERDUE, null, TIMED, true));
        assertTrue(TaskDeadlines.isOverdue(TaskStatusCatalog.OVERDUE, null, TIMED, false));
    }

    @Test
    void c3OffMeansNoComputedOverdue_AC27() {
        LocalDateTime late = TIMED.plusDays(3);
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.IN_PROGRESS, TIMED, late, false));
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.REVIEW_A2, TIMED, late, false));
        // deadlinePassed is a plain fact, not the switch's doing (the FE prompt of AC26 still needs it).
        assertTrue(TaskDeadlines.deadlinePassed(TIMED, late));
    }

    @Test
    void reminderWindowsDoNotOverlap_AC25() {
        // Due 18:00. EARLY in (due-24h, due-1h], LATE in (due-1h, due), nothing after.
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(25), H24), "more than 24h away");
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(24), H24));
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(2), H24));
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusMinutes(61), H24));
        assertEquals(TaskDeadlines.Reminder.LATE, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(1), H24));
        assertEquals(TaskDeadlines.Reminder.LATE, TaskDeadlines.reminderDue(TIMED, TIMED.minusMinutes(5), H24));
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED, H24), "due now: the overdue sweep's turn");
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED.plusMinutes(1), H24));
    }

    @Test
    void remindersOfADateOnlyDeadlineCountFromTheEndOfTheDay() {
        // Due 23:59:59: the 1h reminder belongs to 23:00, the 24h one to the start of that day.
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(DATE_ONLY, DAY.atTime(9, 0), H24));
        assertEquals(TaskDeadlines.Reminder.LATE, TaskDeadlines.reminderDue(DATE_ONLY, DAY.atTime(23, 0), H24));
        assertNull(TaskDeadlines.reminderDue(DATE_ONLY, DAY.minusDays(1).atTime(23, 0), H24));
    }

    @Test
    void displayPrintsTheCalendarValueAsEntered() {
        assertEquals("18:00 05/10/2026", TaskDeadlines.display(TIMED));
        assertEquals("hết ngày 05/10/2026", TaskDeadlines.display(DATE_ONLY));
        assertEquals("", TaskDeadlines.display(null));
    }

    @Test
    void theSqlWideningCoversEveryDueShift() {
        assertEquals(Duration.between(DATE_ONLY, TaskDeadlines.dueAt(DATE_ONLY)), TaskDeadlines.MAX_DUE_SHIFT);
    }
}
