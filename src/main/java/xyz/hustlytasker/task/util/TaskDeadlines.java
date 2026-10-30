package xyz.hustlytasker.task.util;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Spec v2 §9.6 / R3' / §13 — the ONE reading of a task's deadline. The hourly overdue sweep (D1/E2/D2), the 24h/1h
 * reminders, the {@code overdue}/{@code deadlinePassed} flags on task responses and the production analytics overdue count
 * all go through here, so a task can never be "late" on one screen and "on time" on another.
 *
 * <p><b>Due instant.</b> {@code Task.deadline} is a calendar value ({@code timestamp}, no zone): the FE sends the wall time
 * the user picked ({@code ${date}T${time}:00}) and the API keeps it as-is — Vietnam time (§11 "Giờ hiển thị là giờ Việt
 * Nam"; {@link #display} prints it unshifted). A deadline whose time is exactly {@code 00:00:00} is a date-only deadline
 * and is due at the END of that day ({@code 23:59:59}); any other value is due at that time. A deadline set deliberately
 * to midnight cannot be told apart from a date-only one and is read as "end of that day" — the generous reading.
 *
 * <p><b>"Now" is read in the same frame: {@link #now(Clock)}, never {@code LocalDateTime.now(clock)}.</b> Production runs
 * with {@code TZ=UTC}, so the server's wall clock is 7 hours behind the deadline's: every flip, notice and flag would come
 * 7 hours late, and a date-only deadline would only end at 06:59:59 the next morning.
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
     * The zone deadlines are typed in: the agency's (Vietnam). The same default as {@code app.notification.quiet-hours-zone};
     * a constant, not a setting, because it describes stored data — changing it would silently move every existing
     * deadline.
     */
    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    /** The current wall time in {@link #ZONE} — the only "now" a deadline may be compared with. */
    public static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock.withZone(ZONE));
    }

    /**
     * N81 (SQL audit 2026-10-29) — a stamp the database wrote in UTC ({@code Task.completedAt}, the V104 trigger) read as
     * wall time in {@link #ZONE}, so it can be compared with a deadline. {@code null} stays {@code null}.
     */
    public static LocalDateTime toZone(LocalDateTime utcStamp) {
        return utcStamp == null ? null : utcStamp.atZone(ZoneOffset.UTC).withZoneSameInstant(ZONE).toLocalDateTime();
    }

    /** When a date-only deadline falls due. */
    public static final LocalTime END_OF_DAY = LocalTime.of(23, 59, 59);

    /**
     * How much later than the stored value a due instant can be (a date-only deadline: +23:59:59). SQL that pre-filters on
     * the raw {@code deadline} column widens its range by this, and the exact rule is applied here afterwards.
     */
    public static final Duration MAX_DUE_SHIFT = Duration.ofSeconds(86_399);

    /** The late reminder: §9.6 "1 giờ trước hạn". */
    public static final Duration LATE_REMINDER = Duration.ofHours(1);

    /** The early reminder: §9.6 "24 giờ trước hạn" (also {@code app.notification.deadline-approaching-hours}). */
    public static final Duration EARLY_REMINDER = Duration.ofHours(24);

    private static final DateTimeFormatter TIME_AND_DATE = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** The two reminder milestones of §9.6, each sent once per (task, editor, deadline). */
    public enum Reminder {
        /** 24 hours (or {@code deadline-approaching-hours}) before the due instant. */
        EARLY,
        /** 1 hour before the due instant. */
        LATE
    }

    /** {@code true} for a date-only deadline (time exactly 00:00:00). */
    public static boolean isDateOnly(LocalDateTime deadline) {
        return deadline != null && LocalTime.MIDNIGHT.equals(deadline.toLocalTime());
    }

    /** When the deadline falls due (see class javadoc); {@code null} when there is no deadline. */
    public static LocalDateTime dueAt(LocalDateTime deadline) {
        if (deadline == null) {
            return null;
        }
        return isDateOnly(deadline) ? deadline.toLocalDate().atTime(END_OF_DAY) : deadline;
    }

    /** The due instant is strictly before {@code now}. Pure fact, no switch: the FE's "set a new deadline?" prompt (AC26). */
    public static boolean deadlinePassed(LocalDateTime deadline, LocalDateTime now) {
        LocalDateTime due = dueAt(deadline);
        return due != null && now != null && due.isBefore(now);
    }

    /** The overdue flag (§9.6, §13) — see class javadoc. {@code c3} is the task's workspace switch C3. */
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

    /**
     * The reminder whose window {@code now} is in, or {@code null}: {@link Reminder#LATE} when the due instant is within
     * (now, now + 1h], {@link Reminder#EARLY} when it is within (now + 1h, now + {@code earlyLead}]. The windows do not
     * overlap, so one sweep never sends both; a task assigned less than an hour before its deadline only gets the late one.
     */
    public static Reminder reminderDue(LocalDateTime deadline, LocalDateTime now, Duration earlyLead) {
        LocalDateTime due = dueAt(deadline);
        if (due == null || now == null || !due.isAfter(now)) {
            return null;
        }
        if (!due.isAfter(now.plus(LATE_REMINDER))) {
            return Reminder.LATE;
        }
        return !due.isAfter(now.plus(earlyLead)) ? Reminder.EARLY : null;
    }

    /**
     * The deadline as the person who set it reads it, for notices: {@code "18:00 05/10/2026"}, or
     * {@code "hết ngày 05/10/2026"} for a date-only deadline. The stored calendar value is printed as-is (it is the wall
     * time the agency typed), never shifted by the server zone.
     */
    public static String display(LocalDateTime deadline) {
        if (deadline == null) {
            return "";
        }
        return isDateOnly(deadline) ? "hết ngày " + DATE.format(deadline) : TIME_AND_DATE.format(deadline);
    }
}
