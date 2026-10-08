package xyz.hustlytasker.review.dto.response;

import java.time.LocalDate;
import java.util.List;

/**
 * VX-E10 — how far a project (a brand with its campaigns, or one campaign) is, with the formula spelled out so the
 * number explains itself:
 * <ul>
 *   <li>every live task counts once ({@code taskCount}; cancelled and archived ones don't count);</li>
 *   <li>a completed task counts 1;</li>
 *   <li>a parent deliverable not yet completed counts the share of its outputs the client approved — its outputs are
 *       never counted as tasks of their own, so nothing is counted twice;</li>
 *   <li>anything else counts 0.</li>
 * </ul>
 * {@code percent} = round(100 × {@code doneUnits} / {@code taskCount}); 0 for a project with no tasks.
 */
public record ProjectProgressResponse(
        int percent,
        double doneUnits,
        int taskCount,
        int completedTasks,
        /**
         * VX-NAV-PROJECT-CREATE — the automatic period: the earliest and latest deadline among the project's live
         * tasks, or null when none of them has one. This is what a project without its own dates is described by,
         * and the tasks are already loaded here to count progress, so it costs nothing to answer.
         */
        LocalDate firstDeadline,
        LocalDate lastDeadline,
        List<ParentProgress> parents
) {
    /** A parent that is part-way: which one, and how many of its outputs the client approved. */
    public record ParentProgress(String taskId, String title, int approvedOutputs, int outputs) {
    }
}
