package xyz.hustlytasker.task.util;

import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.Task;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

/**
 * Spec v2 §9.6 / R3' / §13 — the ONE reading of a task's deadline. The hourly overdue sweep (D1/E2/D2), the 24h/1h
 * reminders, the {@code overdue}/{@code deadlinePassed} flags on task responses and the production analytics overdue count
 * all go through here, so a task can never be "late" on one screen and "on time" on another.
 *
 * <p><b>Deadline time zones (V108, owner decision 2026-10-28: "absolute moment").</b> {@code Task.deadline} is the DUE
 * MOMENT, stored as a UTC wall time in a plain {@code timestamp} column — the convention of every other moment of the
 * schema. Two more columns say how it was set: {@code deadlineAllDay} (the whole calendar day in the zone below; the stored
 * moment is then 23:59:59 of that local day) and {@code deadlineTimeZone} (IANA zone of whoever set it; null reads as
 * {@link #ZONE}). So the due instant IS the stored value — no "+23:59:59 for a date-only deadline" any more: that rule was
 * applied once, when the deadline was written ({@link #parse}) or converted (V108).
 *
 * <p><b>"Now" is read in the same frame: {@link #now(Clock)} (UTC), never {@code LocalDateTime.now(clock)}</b> — the bean
 * clock follows the JVM zone, which is UTC in production but not on a developer's machine.
 *
 * <p><b>Overdue</b> (§9.6, §13) is the status Quá hạn, or — while switch C3 is on — a production task with an editor
 * (D1 flips it at the next hourly sweep) or a review-group task (D2: flag only, status and pay unchanged) whose due
 * instant has passed. The queue (no editor), closed tasks and unknown statuses are never overdue. One exception, on
 * purpose: a deadline that passed while C3 was off is never flipped nor announced after C3 comes back (§7.1, the sweep's
 * C3 marks), yet the flag still says "late" — it is, and reading the marks on every response is not worth it.
 */
public final class TaskDeadlines {

    private TaskDeadlines() {
    }

    /**
     * The default zone: the agency's (Vietnam). A deadline sent without an offset (old clients, MCP) is Vietnam wall time;
     * a stored deadline or a person without a zone reads as this one.
     */
    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** The frame {@code Task.deadline} is stored in. */
    public static final ZoneOffset STORAGE = ZoneOffset.UTC;

    /** The current UTC wall time — the only "now" a stored deadline may be compared with. */
    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock.withZone(STORAGE));
    }

    /** The local time an all-day deadline falls due at, in its own zone. */
    public static final LocalTime END_OF_DAY = LocalTime.of(23, 59, 59);

    /** The late reminder: §9.6 "1 giờ trước hạn". */
    public static final Duration LATE_REMINDER = Duration.ofHours(1);

    /** The early reminder: §9.6 "24 giờ trước hạn" (also {@code app.notification.deadline-approaching-hours}). */
    public static final Duration EARLY_REMINDER = Duration.ofHours(24);

    /** The two reminder milestones of §9.6, each sent once per (task, editor, deadline). */
    public enum Reminder {
        /** 24 hours (or {@code deadline-approaching-hours}) before the due instant. */
        EARLY,
        /** 1 hour before the due instant. */
        LATE
    }

    /**
     * A deadline as set: the due moment ({@code utc}, UTC wall time), whether it is a whole day, and the zone it was set in
     * (never null here). {@link #date()} is the calendar date of the deadline in that zone — for an all-day deadline, THE
     * date the person picked.
     */
    public record Value(LocalDateTime utc, boolean allDay, String timeZone) {

        public Instant instant() {
            return utc.toInstant(STORAGE);
        }

        public ZoneId zone() {
            return zoneOr(timeZone, ZONE);
        }

        public LocalDate date() {
            return instant().atZone(zone()).toLocalDate();
        }

        /** The task's deadline, or null when it has none. */
        public static Value of(Task task) {
            if (task == null || task.getDeadline() == null) {
                return null;
            }
            return new Value(task.getDeadline(), Boolean.TRUE.equals(task.getDeadlineAllDay()),
                    zoneOr(task.getDeadlineTimeZone(), ZONE).getId());
        }
    }

    /** Writes the three deadline fields of {@code task} ({@code null} = no deadline). */
    public static void apply(Task task, Value value) {
        task.setDeadline(value == null ? null : value.utc());
        task.setDeadlineAllDay(value != null && value.allDay());
        task.setDeadlineTimeZone(value == null ? null : value.timeZone());
    }

    /** A stored or profile zone, leniently: null, blank or unknown = {@code fallback} (reading must never fail). */
    public static ZoneId zoneOr(String zoneId, ZoneId fallback) {
        if (zoneId == null || zoneId.isBlank()) {
            return fallback;
        }
        try {
            return ZoneId.of(zoneId.trim());
        } catch (DateTimeException e) {
            return fallback;
        }
    }

    /**
     * A zone a client sent: an IANA region id the JDK knows ({@code ZoneId.of}; "Europe/London", "UTC"), else 400. A bare
     * offset ("+07:00", "GMT+7") is refused: it does not follow daylight saving, so "the end of that day" would drift.
     */
    public static ZoneId requireZone(String zoneId, String field) {
        try {
            ZoneId zone = ZoneId.of(zoneId.trim());
            if (!(zone instanceof ZoneOffset) && ZoneId.getAvailableZoneIds().contains(zone.getId())) {
                return zone;
            }
        } catch (DateTimeException e) {
            // the 400 below
        }
        throw new AppException(ErrorCode.BAD_REQUEST, field + " is not a known time zone (IANA id, e.g. Europe/London)");
    }

    /** UTC wall time of {@code instant}. */
    public static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, STORAGE);
    }

    /** The instant of a stored UTC wall time. */
    public static Instant instant(LocalDateTime utc) {
        return utc == null ? null : utc.toInstant(STORAGE);
    }

    /** A stored UTC wall time as the wall time of {@code zone} (e.g. the bean clock's, for code that reads in it). */
    public static LocalDateTime inZone(LocalDateTime utc, ZoneId zone) {
        return utc == null ? null : LocalDateTime.ofInstant(utc.toInstant(STORAGE), zone);
    }

    /** 23:59:59 of {@code date} in {@code zone}, as UTC — the due moment of an all-day deadline. */
    public static LocalDateTime endOfDay(LocalDate date, ZoneId zone) {
        return utc(date.atTime(END_OF_DAY).atZone(zone).toInstant());
    }

    /** {@code wall} read in {@code zone}, as UTC (a gap of a DST change moves forward, as {@code ZonedDateTime} does). */
    public static LocalDateTime toUtc(LocalDateTime wall, ZoneId zone) {
        return utc(wall.atZone(zone).toInstant());
    }

    /**
     * The one reader of a deadline a client sends (POST/PATCH tasks, batch rows, bulk edit, duplicate, client requests,
     * MCP). {@code null} when neither {@code deadline} nor {@code deadlineDate} is given (nothing to set — a zone alone is
     * still checked). Every malformed input is a 400 ({@link ErrorCode#BAD_REQUEST}, its message says which field).
     * <ul>
     *   <li>{@code deadline} with an offset or Z ({@code 2026-10-29T11:00:00Z}, {@code 2026-10-29T18:00:00+07:00}): that
     *       moment. {@code deadlineAllDay = true} turns it into the whole day it falls on in the zone.</li>
     *   <li>{@code deadlineDate} ({@code yyyy-MM-dd}), or a {@code deadline} that is a bare date: the whole day in the zone
     *       ({@code deadlineAllDay} may be omitted or true, never false).</li>
     *   <li>{@code deadline} WITHOUT an offset ({@code 2026-10-29T18:00:00} — the old web, old clients, MCP): read the OLD
     *       way, as wall time in {@code deadlineTimeZone} or, when none is sent, in Vietnam (never the caller's zone: that
     *       is what every such client meant), and {@code T00:00:00} means the whole day unless
     *       {@code deadlineAllDay = false} says otherwise.</li>
     * </ul>
     * The zone is {@code deadlineTimeZone} when sent (an IANA id, else 400), otherwise {@code defaultZone} — the caller's
     * own zone ({@code User.timeZone}, Vietnam when unset) — for the first two forms.
     */
    public static Value parse(String deadline, String deadlineDate, Boolean allDay, String timeZone, ZoneId defaultZone) {
        String raw = blankToNull(deadline);
        String date = blankToNull(deadlineDate);
        String zoneText = blankToNull(timeZone);
        ZoneId sentZone = zoneText == null ? null : requireZone(zoneText, "deadlineTimeZone");
        ZoneId zone = sentZone != null ? sentZone : (defaultZone != null ? defaultZone : ZONE);
        if (raw != null && date != null) {
            throw new AppException(ErrorCode.BAD_REQUEST, "Send either deadline or deadlineDate, not both");
        }
        if (raw == null && date == null) {
            return null;
        }
        if (date != null) {
            return allDayOf(parseDate(date, "deadlineDate"), allDay, zone);
        }
        if (raw.length() == 10) {
            return allDayOf(parseDate(raw, "deadline"), allDay, zone);
        }
        try {
            Instant at = OffsetDateTime.parse(raw).toInstant().truncatedTo(ChronoUnit.SECONDS);
            if (Boolean.TRUE.equals(allDay)) {
                LocalDate day = at.atZone(zone).toLocalDate();
                return new Value(endOfDay(day, zone), true, zone.getId());
            }
            return new Value(utc(at), false, zone.getId());
        } catch (DateTimeParseException withoutOffset) {
            // Legacy: no offset = wall time, in Vietnam unless the zone is named.
        }
        LocalDateTime wall;
        try {
            wall = LocalDateTime.parse(raw).truncatedTo(ChronoUnit.SECONDS);
        } catch (DateTimeParseException e) {
            throw new AppException(ErrorCode.BAD_REQUEST,
                    "deadline must be ISO-8601: 2026-10-29T11:00:00Z, 2026-10-29T18:00:00+07:00 or yyyy-MM-dd");
        }
        ZoneId wallZone = sentZone != null ? sentZone : ZONE;
        boolean wholeDay = allDay != null ? allDay : LocalTime.MIDNIGHT.equals(wall.toLocalTime());
        if (wholeDay) {
            return new Value(endOfDay(wall.toLocalDate(), wallZone), true, wallZone.getId());
        }
        return new Value(toUtc(wall, wallZone), false, wallZone.getId());
    }

    private static Value allDayOf(LocalDate day, Boolean allDay, ZoneId zone) {
        if (Boolean.FALSE.equals(allDay)) {
            throw new AppException(ErrorCode.BAD_REQUEST, "A date without a time is an all-day deadline: "
                    + "deadlineAllDay cannot be false (send a deadline with a time instead)");
        }
        return new Value(endOfDay(day, zone), true, zone.getId());
    }

    private static LocalDate parseDate(String text, String field) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new AppException(ErrorCode.BAD_REQUEST, field + " must be a date: yyyy-MM-dd");
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /**
     * The moment availability is asked about for an assignment: the deadline, or now when there is none — as the wall time
     * of {@code clock}, the frame {@code AvailabilityCheckerService.isAvailable} reads its argument in. An all-day deadline
     * is asked at the START of its day in its own zone (the old date-only value was 00:00 of that day), a timed one at its
     * moment (before V108 the Vietnam wall time was read in the clock's zone: 7 hours off in production).
     */
    public static LocalDateTime availabilityTime(Value deadline, Clock clock) {
        if (deadline == null) {
            return LocalDateTime.now(clock);
        }
        Instant at = deadline.allDay() ? deadline.date().atStartOfDay(deadline.zone()).toInstant() : deadline.instant();
        return LocalDateTime.ofInstant(at, clock.getZone());
    }

    /** When the deadline falls due: the stored value itself (UTC); {@code null} when there is no deadline. */
    public static LocalDateTime dueAt(LocalDateTime deadline) {
        return deadline;
    }

    /** The due instant is strictly before {@code now} (UTC). Pure fact, no switch: the FE's "set a new deadline?" (AC26). */
    public static boolean deadlinePassed(LocalDateTime deadline, LocalDateTime now) {
        return deadline != null && now != null && deadline.isBefore(now);
    }

    /** {@link #deadlinePassed(LocalDateTime, LocalDateTime)} for a response's instant. */
    public static boolean deadlinePassed(Instant deadline, LocalDateTime now) {
        return deadlinePassed(utc(deadline), now);
    }

    /** The overdue flag (§9.6, §13) — see class javadoc. {@code c3} is the task's workspace switch C3; {@code now} is UTC. */
    public static boolean isOverdue(String status, LocalDateTime deadline, LocalDateTime now, boolean c3) {
        if (status == null) {
            return false;
        }
        if (TaskStatusCatalog.OVERDUE.equals(status)) {
            // A status, not a computation: whoever set it (D1, E1, a manager), the task is overdue — C3 or not.
            return true;
        }
        if (!c3) {
            return false;
        }
        return (TaskStatusCatalog.OVERDUE_ELIGIBLE.contains(status) || TaskStatusCatalog.REVIEW_GROUP.contains(status))
                && deadlinePassed(deadline, now);
    }

    /** {@link #isOverdue(String, LocalDateTime, LocalDateTime, boolean)} for a response's instant. */
    public static boolean isOverdue(String status, Instant deadline, LocalDateTime now, boolean c3) {
        return isOverdue(status, utc(deadline), now, c3);
    }

    /**
     * The reminder whose window {@code now} is in, or {@code null}: {@link Reminder#LATE} when the due instant is within
     * (now, now + 1h], {@link Reminder#EARLY} when it is within (now + 1h, now + {@code earlyLead}]. The windows do not
     * overlap, so one sweep never sends both; a task assigned less than an hour before its deadline only gets the late one.
     */
    public static Reminder reminderDue(LocalDateTime deadline, LocalDateTime now, Duration earlyLead) {
        if (deadline == null || now == null || !deadline.isAfter(now)) {
            return null;
        }
        if (!deadline.isAfter(now.plus(LATE_REMINDER))) {
            return Reminder.LATE;
        }
        return !deadline.isAfter(now.plus(earlyLead)) ? Reminder.EARLY : null;
    }
}
