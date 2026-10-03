package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;

import java.util.List;

/**
 * Spec v2 §14 — read side of the task status history: every change AND every skipped automation, oldest first. Staff
 * only: the same guard as reading the task itself (workspace member; an editor only for tasks they may see). There is no
 * guest or client route to it.
 */
public interface TaskStatusHistoryService {

    List<TaskStatusHistoryResponse> getStatusHistory(String callerUserId, String taskId);
}
