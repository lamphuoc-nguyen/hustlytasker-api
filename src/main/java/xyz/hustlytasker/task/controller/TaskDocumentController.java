package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.SaveTaskDocumentRequest;
import xyz.hustlytasker.task.dto.response.TaskDocumentResponse;
import xyz.hustlytasker.task.service.TaskDocumentService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task document API", description = "VX-D26 — the text of a Document task (script, brief, copy)")
public class TaskDocumentController {

    private final TaskDocumentService taskDocumentService;

    @GetMapping("/api/v1/tasks/{taskId}/document")
    @Operation(summary = "Read a Document task's text (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<TaskDocumentResponse>> get(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskDocumentService.get(userId, taskId)));
    }

    @PutMapping("/api/v1/tasks/{taskId}/document")
    @Operation(summary = "Save a Document task's text against the version it was read at (admin or assignee; 1384 on conflict)")
    public ResponseEntity<ApiResponse<TaskDocumentResponse>> save(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SaveTaskDocumentRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskDocumentService.save(userId, taskId, request)));
    }
}
