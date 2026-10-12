package xyz.hustlytasker.task.dto.response;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Velox production analytics (VX-D25) for one workspace, with the filters applied. What is counted, so the numbers can
 * be trusted:
 *
 * <ul>
 *   <li>A task is counted once — its outputs and versions are files on it, never extra tasks. Cancelled and archived
 *       tasks are left out.</li>
 *   <li>With a date range, a task is in it when its due date falls inside; a task with no due date, when it was
 *       created inside.</li>
 *   <li>{@code onTimeCompleted} of {@code completedWithDueDate} (VX-E17): completed tasks whose completion time is at or
 *       before the due date they had when completed — both stamped by a DB trigger on every completing path, in
 *       {@code timeZone}. Completed tasks with no due date then (or completed before V48) can't be on time or late and
 *       are left out; zero of them means "nothing to rate", not a low rate.</li>
 *   <li>{@code pipeline}: the same stage roll-up as the project board — waiting, assigned, inProgress (incl.
 *       Revision), review (internal A2–A4), clientReview (A5–A7), overdue, completed.</li>
 *   <li>{@code overdue}: tasks marked "Quá hạn", plus — while switch C3 is on — tasks with an editor or in review past their
 *       due instant (a date-only due date ends at 23:59:59); the same rule as a task's own {@code overdue} flag.</li>
 * </ul>
 */
public record ProductionAnalyticsResponse(
        LocalDate from,
        LocalDate to,
        int tasks,
        int completed,
        int completedWithDueDate,
        int onTimeCompleted,
        int awaitingInternalReview,
        int awaitingClientReview,
        int overdue,
        Map<String, Integer> pipeline,
        List<Member> team,
        int unassignedOpen,
        /** The zone due dates and completion times are read in (the server's). */
        String timeZone
) {

    /** One assignee's load in scope: open (not completed) tasks, overdue among them, and completed. */
    public record Member(String userId, String name, String avatarUrl, int open, int overdue, int completed) {
    }
}
