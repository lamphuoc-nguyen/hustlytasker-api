package xyz.hustlytasker.notification.service;

/**
 * UX core-flow D13 (owner decision: a member removed from a folder or from the agency keeps their name on their tasks, is
 * not sent back to the queue, and gets no task notices) — may this person still be told about this task?
 *
 * <p>Declared here because {@code notification} never depends on {@code task} (see this module's {@code package-info});
 * the task module answers it ({@code task.util.TaskPeople}). {@link StaffNotifier} asks it for every notice that names a
 * task, when the notice is delivered (after the action committed), and the hourly/daily digest asks it again before it
 * emails a row of a task. Optional for both: without an answer (a test that builds the path by hand) every notice goes,
 * exactly as before.
 */
public interface TaskNoticeAudience {

    /**
     * {@code false} only when the task is known and {@code userId} is no longer an active member of the task's folder: no
     * member row there (removed from the folder, or from the agency, which removes every folder row) or an account locked
     * for good (role LOCKED or CLIENT — the same "active member" as {@code TaskManagerResolver}). A task that no longer
     * exists, or has no folder, answers {@code true}: nothing is known that would make the notice wrong.
     */
    boolean mayBeTold(String userId, String taskId);
}
