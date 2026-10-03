package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.response.TaskStatusHistoryResponse;
import xyz.hustlytasker.task.service.TaskStatusHistoryService;

import java.util.List;

/**
 * Spec v2 §14 — "managers read the status history right in the task detail and the player; clients never see it". Under
 * the authenticated {@code /api/v1/tasks/**} tree: the public share trees ({@code /api/v1/review/share/**},
 * {@code /api/v1/portal/share/**}) have no route to it.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Task status history API", description = "Every status change and every skipped automation of a task")
public class TaskStatusHistoryController {

    private final TaskStatusHistoryService taskStatusHistoryService;

    @GetMapping("/api/v1/tasks/{taskId}/status-history")
    @Operation(summary = "Status history of a task, oldest first — changes and skipped automations (workspace MEMBER+, "
            + "editors only for tasks they can see)")
    public ResponseEntity<ApiResponse<List<TaskStatusHistoryResponse>>> getStatusHistory(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(taskStatusHistoryService.getStatusHistory(userId, taskId)));
    }
}
