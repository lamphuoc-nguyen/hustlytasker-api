package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec v2 §9.6 (W2) — the one due-instant rule shared by the cron, the reminders, the overdue flag and the analytics; and
 * V103 (deadline time zones) — the one reader of a deadline a client sends.
 */
class TaskDeadlinesTest {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    /** 18:00 Vietnam on 5 Oct 2026, stored as UTC. */
    private static final LocalDateTime TIMED = LocalDateTime.of(2026, 10, 5, 11, 0);
    private static final Duration H24 = Duration.ofHours(24);

    private static AppException badRequest(Runnable call) {
        AppException e = assertThrows(AppException.class, call::run);
        assertEquals(ErrorCode.BAD_REQUEST, e.getErrorCode());
        return e;
    }

    /** V103: deadlines are UTC moments; "now" is UTC whatever the clock's zone. */
    @Test
    void nowIsUtcWhateverTheClocksZone() {
        Instant instant = Instant.parse("2026-10-05T11:00:00Z");
        assertEquals(TIMED, TaskDeadlines.now(Clock.fixed(instant, ZoneId.of("UTC"))));
        assertEquals(TIMED, TaskDeadlines.now(Clock.fixed(instant, ZoneId.of("America/New_York"))));
        assertEquals(TIMED, TaskDeadlines.now(Clock.fixed(instant, VN)));
    }

    @Test
    void theStoredValueIsTheDueMoment() {
        assertEquals(TIMED, TaskDeadlines.dueAt(TIMED));
        // V103: 00:00 is a real time now — the all-day rule was applied when the deadline was written.
        LocalDateTime midnight = LocalDate.of(2026, 10, 5).atStartOfDay();
        assertEquals(midnight, TaskDeadlines.dueAt(midnight));
    }

    @Test
    void noDeadlineIsNeverDueNorPassed() {
        assertNull(TaskDeadlines.dueAt(null));
        assertFalse(TaskDeadlines.deadlinePassed((LocalDateTime) null, TIMED));
        assertNull(TaskDeadlines.reminderDue(null, TIMED, H24));
    }

    @Test
    void deadlinePassedIsStrictlyAfterTheDueInstant() {
        assertFalse(TaskDeadlines.deadlinePassed(TIMED, TIMED), "at the due instant it is not late yet");
        assertTrue(TaskDeadlines.deadlinePassed(TIMED, TIMED.plusSeconds(1)));
        assertTrue(TaskDeadlines.deadlinePassed(TaskDeadlines.instant(TIMED), TIMED.plusSeconds(1)));
    }

    // ---- all-day deadlines across zones -------------------------------------------------------------------------

    @Test
    void aLondonAllDayDeadlineIsNotOverdueAt2330LondonButIsAt0001() {
        TaskDeadlines.Value due = TaskDeadlines.parse(null, "2026-10-29", true, "Europe/London", VN);
        // 29 Oct 2026 is GMT (BST ended on 25 Oct): 23:59:59 London = 23:59:59 UTC.
        assertEquals(LocalDateTime.of(2026, 10, 29, 23, 59, 59), due.utc());
        assertTrue(due.allDay());
        assertEquals("Europe/London", due.timeZone());
        assertEquals(LocalDate.of(2026, 10, 29), due.date());

        LocalDateTime at2330London = TaskDeadlines.utc(LocalDateTime.of(2026, 10, 29, 23, 30).atZone(LONDON).toInstant());
        LocalDateTime at0001London = TaskDeadlines.utc(LocalDateTime.of(2026, 10, 30, 0, 1).atZone(LONDON).toInstant());
        assertFalse(TaskDeadlines.isOverdue(TaskStatusCatalog.IN_PROGRESS, due.utc(), at2330London, true));
        assertTrue(TaskDeadlines.isOverdue(TaskStatusCatalog.IN_PROGRESS, due.utc(), at0001London, true));
        // The same moment in Vietnam is already 30 Oct 06:30 — the London day is what counts.
        assertFalse(TaskDeadlines.deadlinePassed(due.utc(), at2330London));
    }

    @Test
    void aVietnamAllDayDeadlineEndsAt235959Vietnam_asBeforeV103() {
        TaskDeadlines.Value due = TaskDeadlines.parse(null, "2026-10-05", null, null, VN);
        assertEquals(LocalDateTime.of(2026, 10, 5, 16, 59, 59), due.utc());
        LocalDateTime at2359Vn = TaskDeadlines.toUtc(LocalDateTime.of(2026, 10, 5, 23, 59, 59), VN);
        LocalDateTime nextDayVn = TaskDeadlines.toUtc(LocalDateTime.of(2026, 10, 6, 0, 0), VN);
        assertFalse(TaskDeadlines.deadlinePassed(due.utc(), at2359Vn));
        assertTrue(TaskDeadlines.deadlinePassed(due.utc(), nextDayVn));
        // Reminders count from the end of the day: the 1h one belongs to 23:00 Vietnam.
        assertEquals(TaskDeadlines.Reminder.LATE,
                TaskDeadlines.reminderDue(due.utc(), TaskDeadlines.toUtc(LocalDateTime.of(2026, 10, 5, 23, 0), VN), H24));
        assertEquals(TaskDeadlines.Reminder.EARLY,
                TaskDeadlines.reminderDue(due.utc(), TaskDeadlines.toUtc(LocalDateTime.of(2026, 10, 5, 9, 0), VN), H24));
    }

    @Test
    void anAllDayDeadlineFollowsDaylightSaving() {
        // 1 Jul 2026 London is BST (UTC+1): 23:59:59 local = 22:59:59 UTC.
        assertEquals(LocalDateTime.of(2026, 7, 1, 22, 59, 59),
                TaskDeadlines.parse(null, "2026-07-01", true, "Europe/London", VN).utc());
    }

    // ---- parse: the API's input forms ---------------------------------------------------------------------------

    @Test
    void parse_anInstantWithZ() {
        TaskDeadlines.Value v = TaskDeadlines.parse("2026-10-29T11:00:00Z", null, null, null, LONDON);
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), v.utc());
        assertFalse(v.allDay());
        assertEquals("Europe/London", v.timeZone(), "no zone sent: the caller's own");
        assertEquals(Instant.parse("2026-10-29T11:00:00Z"), v.instant());
    }

    @Test
    void parse_anOffsetIsTheSameMoment() {
        TaskDeadlines.Value v = TaskDeadlines.parse("2026-10-29T18:00:00+07:00", null, null, "Asia/Ho_Chi_Minh", LONDON);
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), v.utc());
        assertEquals("Asia/Ho_Chi_Minh", v.timeZone());
    }

    @Test
    void parse_anInstantMarkedAllDayIsTheWholeDayItFallsOnInTheZone() {
        // 23:30 UTC on the 29th is already the 30th in Vietnam.
        TaskDeadlines.Value v = TaskDeadlines.parse("2026-10-29T23:30:00Z", null, true, "Asia/Ho_Chi_Minh", LONDON);
        assertTrue(v.allDay());
        assertEquals(LocalDate.of(2026, 10, 30), v.date());
        assertEquals(LocalDateTime.of(2026, 10, 30, 16, 59, 59), v.utc());
    }

    @Test
    void parse_aDateIsAllDayInTheCallersZoneByDefault() {
        TaskDeadlines.Value v = TaskDeadlines.parse(null, "2026-10-29", null, null, LONDON);
        assertTrue(v.allDay());
        assertEquals("Europe/London", v.timeZone());
        assertEquals(LocalDateTime.of(2026, 10, 29, 23, 59, 59), v.utc());
        // A bare date in the deadline field reads the same way.
        assertEquals(v, TaskDeadlines.parse("2026-10-29", null, null, null, LONDON));
    }

    @Test
    void parse_aLegacyZoneLessValueIsVietnamWallTime_whateverTheCallersZone() {
        TaskDeadlines.Value timed = TaskDeadlines.parse("2026-10-29T18:00:00", null, null, null, LONDON);
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), timed.utc());
        assertFalse(timed.allDay());
        assertEquals("Asia/Ho_Chi_Minh", timed.timeZone());
        // Old web: minutes only, no seconds.
        assertEquals(timed, TaskDeadlines.parse("2026-10-29T18:00", null, null, null, VN));

        TaskDeadlines.Value wholeDay = TaskDeadlines.parse("2026-10-29T00:00:00", null, null, null, LONDON);
        assertTrue(wholeDay.allDay(), "legacy T00:00 = the whole day");
        assertEquals(LocalDateTime.of(2026, 10, 29, 16, 59, 59), wholeDay.utc());
        assertEquals(LocalDate.of(2026, 10, 29), wholeDay.date());

        TaskDeadlines.Value realMidnight = TaskDeadlines.parse("2026-10-29T00:00:00", null, false, null, VN);
        assertFalse(realMidnight.allDay(), "deadlineAllDay=false says it is a real midnight");
        assertEquals(LocalDateTime.of(2026, 10, 28, 17, 0), realMidnight.utc());
    }

    @Test
    void parse_aZoneLessValueWithANamedZoneIsWallTimeThere() {
        TaskDeadlines.Value v = TaskDeadlines.parse("2026-10-29T18:00:00", null, null, "Europe/London", VN);
        assertEquals(LocalDateTime.of(2026, 10, 29, 18, 0), v.utc());
        assertEquals("Europe/London", v.timeZone());
    }

    @Test
    void parse_nothingSentIsNothingToSet() {
        assertNull(TaskDeadlines.parse(null, null, null, null, VN));
        assertNull(TaskDeadlines.parse(" ", "", true, "Europe/London", VN));
    }

    @Test
    void parse_badInputIs400() {
        badRequest(() -> TaskDeadlines.parse("2026-10-29T11:00:00Z", null, null, "Mars/Olympus", VN));
        badRequest(() -> TaskDeadlines.parse(null, null, null, "Not/AZone", VN));
        badRequest(() -> TaskDeadlines.parse("tomorrow", null, null, null, VN));
        badRequest(() -> TaskDeadlines.parse(null, "29/10/2026", null, null, VN));
        badRequest(() -> TaskDeadlines.parse("2026-10-29T11:00:00Z", "2026-10-29", null, null, VN));
        badRequest(() -> TaskDeadlines.parse(null, "2026-10-29", false, null, VN));
    }

    @Test
    void valueOfATaskWithoutAZoneReadsAsVietnam() {
        Task task = Task.builder().deadline(TIMED).build();
        TaskDeadlines.Value v = TaskDeadlines.Value.of(task);
        assertEquals("Asia/Ho_Chi_Minh", v.timeZone());
        assertFalse(v.allDay());
        assertNull(TaskDeadlines.Value.of(Task.builder().build()));
    }

    @Test
    void availabilityIsAskedAtTheDeadline_inTheClocksFrame() {
        Clock utc = Clock.fixed(Instant.parse("2026-10-01T00:00:00Z"), ZoneId.of("UTC"));
        TaskDeadlines.Value timed = TaskDeadlines.parse("2026-10-29T18:00:00+07:00", null, null, null, VN);
        assertEquals(LocalDateTime.of(2026, 10, 29, 11, 0), TaskDeadlines.availabilityTime(timed, utc));
        TaskDeadlines.Value allDay = TaskDeadlines.parse(null, "2026-10-29", null, null, VN);
        assertEquals(LocalDateTime.of(2026, 10, 28, 17, 0), TaskDeadlines.availabilityTime(allDay, utc),
                "an all-day deadline: the start of its day in its zone");
        assertEquals(LocalDateTime.of(2026, 10, 1, 0, 0), TaskDeadlines.availabilityTime(null, utc));
    }

    // ---- the overdue flag and the reminder windows (unchanged rules, UTC frame) -----------------------------------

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
        assertTrue(TaskDeadlines.isOverdue(TaskStatusCatalog.OVERDUE, (LocalDateTime) null, TIMED, true));
        assertTrue(TaskDeadlines.isOverdue(TaskStatusCatalog.OVERDUE, (LocalDateTime) null, TIMED, false));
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
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(25), H24), "more than 24h away");
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(24), H24));
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(2), H24));
        assertEquals(TaskDeadlines.Reminder.EARLY, TaskDeadlines.reminderDue(TIMED, TIMED.minusMinutes(61), H24));
        assertEquals(TaskDeadlines.Reminder.LATE, TaskDeadlines.reminderDue(TIMED, TIMED.minusHours(1), H24));
        assertEquals(TaskDeadlines.Reminder.LATE, TaskDeadlines.reminderDue(TIMED, TIMED.minusMinutes(5), H24));
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED, H24), "due now: the overdue sweep's turn");
        assertNull(TaskDeadlines.reminderDue(TIMED, TIMED.plusMinutes(1), H24));
    }
}
