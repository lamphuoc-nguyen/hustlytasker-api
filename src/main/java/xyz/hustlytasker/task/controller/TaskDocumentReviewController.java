package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.DocumentCommentRequest;
import xyz.hustlytasker.task.dto.request.DocumentCommentStatusRequest;
import xyz.hustlytasker.task.dto.response.DocumentCommentResponse;
import xyz.hustlytasker.task.dto.response.DocumentRevisionResponse;
import xyz.hustlytasker.task.service.TaskDocumentReviewService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task document review API", description = "VX-E04 — versions of a Document task and notes anchored to its text")
public class TaskDocumentReviewController {

    private final TaskDocumentReviewService reviewService;

    @GetMapping("/api/v1/tasks/{taskId}/document/versions")
    @Operation(summary = "The document's frozen versions, newest first, without text (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<List<DocumentRevisionResponse>>> versions(
            @PathVariable String taskId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.versions(userId, taskId)));
    }

    @GetMapping("/api/v1/tasks/{taskId}/document/versions/{number}")
    @Operation(summary = "One frozen version with its text (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<DocumentRevisionResponse>> version(
            @PathVariable String taskId, @PathVariable int number,
            @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.version(userId, taskId, number)));
    }

    @PostMapping("/api/v1/tasks/{taskId}/document/versions")
    @Operation(summary = "Freeze the text as the next version (admin or assignee; unchanged text returns the latest; 1397 when empty)")
    public ResponseEntity<ApiResponse<DocumentRevisionResponse>> createVersion(
            @PathVariable String taskId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.createVersion(userId, taskId)));
    }

    @GetMapping("/api/v1/tasks/{taskId}/document/comments")
    @Operation(summary = "Notes on the document, oldest first, replies included (workspace MEMBER+)")
    public ResponseEntity<ApiResponse<List<DocumentCommentResponse>>> comments(
            @PathVariable String taskId, @AuthenticationPrincipal(expression = "id") String userId) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.comments(userId, taskId)));
    }

    @PostMapping("/api/v1/tasks/{taskId}/document/comments")
    @Operation(summary = "Comment on / suggest a change to quoted text, or reply (workspace MEMBER+; 1398 when malformed)")
    public ResponseEntity<ApiResponse<DocumentCommentResponse>> addComment(
            @PathVariable String taskId, @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody DocumentCommentRequest request) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.addComment(userId, taskId, request)));
    }

    @PatchMapping("/api/v1/tasks/{taskId}/document/comments/{commentId}/status")
    @Operation(summary = "Resolve / reopen a comment (author or editor), accept / reject a suggestion (editor only — 1400)")
    public ResponseEntity<ApiResponse<DocumentCommentResponse>> setStatus(
            @PathVariable String taskId, @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody DocumentCommentStatusRequest request) {
        return ResponseEntity.ok(ApiResponse.success(reviewService.setStatus(userId, taskId, commentId, request.status())));
    }

    @DeleteMapping("/api/v1/tasks/{taskId}/document/comments/{commentId}")
    @Operation(summary = "Delete one's own note, with its replies (1399 for anyone else)")
    public ResponseEntity<ApiResponse<Void>> deleteComment(
            @PathVariable String taskId, @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId) {
        reviewService.deleteComment(userId, taskId, commentId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
