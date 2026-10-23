package xyz.hustlytasker.review.service;

import xyz.hustlytasker.review.dto.response.TaskClientNoteResponse;

import java.util.List;

/** UX core-flow B2 (V101) — the staff read of a task's client notes. */
public interface TaskClientNoteService {

    /**
     * Every client note of the task, newest first. The guard is the task read's own ({@code TaskAccessGuard}, the
     * {@code GET /tasks/{id}} path): a workspace OWNER/ADMIN for any task; a MEMBER (Editor) for their own task or one in
     * the marketplace pool; anyone else gets 1125 (404) exactly like a task that does not exist.
     */
    List<TaskClientNoteResponse> list(String callerUserId, String taskId);
}
