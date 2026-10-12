package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Spec v2 §14 — read side of the task status history: every change AND every skipped automation, oldest first. Staff
 * only: the same guard as reading the task itself (workspace member; an editor only for tasks they may see). There is no
 * guest or client route to it.
 */
public interface TaskStatusHistoryService {

    List<TaskStatusHistoryResponse> getStatusHistory(String callerUserId, String taskId);

    /**
     * The review player's read of one cut (W7, {@code GET /review/assets/{assetId}/status-history}): the rows of
     * {@code taskId} tied to {@code assetId} and the task-level rows tied to no cut, mapped exactly as
     * {@link #getStatusHistory} (same names, same admin-only {@code actorEmail}). The same task guard applies, but a
     * caller who may not read the task (an editor who sees the cut through a shared project folder, not as their own task)
     * gets an empty list rather than an error: the player still shows the cut's own activity.
     */
    List<TaskStatusHistoryResponse> getStatusHistoryForAsset(String callerUserId, String taskId, String assetId);

    /**
     * Staff names exactly as the history writes them (nickname, else username), by user id. Ids of deleted accounts are
     * absent. For other history views (the review player's cut activity) so one person reads the same everywhere.
     */
    Map<String, String> staffNames(Collection<String> userIds);
}
