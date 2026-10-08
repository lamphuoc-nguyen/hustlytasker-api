package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.CreateTaskColumnRequest;
import xyz.hustlytasker.task.dto.request.SetTaskColumnValueRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskColumnRequest;
import xyz.hustlytasker.task.dto.response.TaskColumnsResponse;

/**
 * VX-TASK-COLUMN-MENU-001 — the custom columns of one project's task list, and the values stored under them.
 *
 * <p>A column belongs to the project you added it on, and to that project only: no inheritance between a brand and its
 * campaigns, because a column that appears in one list and not another for reasons nobody can see is worse than adding
 * it twice. Values are per task, so a brand's column can hold values for a campaign's task shown in the brand's list.
 */
public interface TaskColumnService {

    /** Every column of this project and every value under those columns. Workspace MEMBER+. */
    TaskColumnsResponse columns(String callerUserId, String workspaceId, Integer clientId);

    TaskColumnsResponse.ColumnView create(String callerUserId, String workspaceId, Integer clientId,
                                          CreateTaskColumnRequest request);

    /** Rename, or change a SELECT's options. The type never changes. */
    TaskColumnsResponse.ColumnView update(String callerUserId, String workspaceId, String columnId,
                                          UpdateTaskColumnRequest request);

    /** Deletes the column and everything stored under it. */
    void delete(String callerUserId, String workspaceId, String columnId);

    /** Set (or, with a blank value, clear) one task's value for one column. */
    void setValue(String callerUserId, String taskId, String columnId, SetTaskColumnValueRequest request);
}
