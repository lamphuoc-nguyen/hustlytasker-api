package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.request.SaveTaskDocumentRequest;
import xyz.hustlytasker.task.dto.response.TaskDocumentResponse;

/** VX-D26 — the text of a DOCUMENT task (script, brief, copy), written in the app's own editor. */
public interface TaskDocumentService {

    /** Any member of the task's workspace — the same rule as reading the task. */
    TaskDocumentResponse get(String callerUserId, String taskId);

    /** Workspace admin or the task's current assignee; refused on a stale {@code baseVersion} (1384). */
    TaskDocumentResponse save(String callerUserId, String taskId, SaveTaskDocumentRequest request);
}
