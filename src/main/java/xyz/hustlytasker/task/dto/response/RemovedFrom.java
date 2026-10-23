package xyz.hustlytasker.task.dto.response;

/**
 * UX core-flow D13 — where a task's assignee or Manager was removed from, read from membership as it is now (removal deletes
 * the membership rows; no date is kept, so none is sent). See {@code task.util.TaskPeople}.
 */
public enum RemovedFrom {
    /** No staff access to the folder's agency any more (no ProfileAccess row with role OWNER, ADMIN or USER). */
    AGENCY,
    /** Still on the agency's team, but no longer a member of the task's folder. */
    FOLDER
}
