package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.TaskMediaSummaryResponse;

import java.util.Collection;
import java.util.List;

/**
 * Velox task rows — output count, latest version and poster for a page of tasks in one call. Lives in {@code review}
 * because {@code review -> task} is the allowed edge; {@code task} can't read review tables.
 */
public interface TaskMediaSummaryService {

    /** At most {@link #MAX_TASKS} ids; ids outside the workspace just don't match. Workspace MEMBER+. */
    List<TaskMediaSummaryResponse> summarize(String callerUserId, String workspaceId, Collection<String> taskIds);

    int MAX_TASKS = 200;
}
