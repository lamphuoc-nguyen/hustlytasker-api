package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.TaskClientNoteResponse;
import xyz.hustlytasker.review.service.TaskClientNoteService;

import java.util.List;

/** UX core-flow B2 (V101) — a task's client notes for staff. Signed-in staff only: not under any public share prefix. */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review · Client notes", description = "The client's portal Request changes notes of a task, per version")
public class TaskClientNoteController {

    private final TaskClientNoteService taskClientNoteService;

    @GetMapping("/api/v1/tasks/{taskId}/client-notes")
    @Operation(summary = "B2: the client's portal notes of a task, newest first, each with its version and date. Same guard "
            + "as reading the task (1125 otherwise).")
    public ResponseEntity<ApiResponse<List<TaskClientNoteResponse>>> list(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskClientNoteService.list(userId, taskId)));
    }
}
