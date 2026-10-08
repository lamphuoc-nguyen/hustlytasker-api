package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.TaskMediaSummaryResponse;
import xyz.hustlytasker.review.service.TaskMediaSummaryService;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Review · Task media", description = "Velox: số output, version mới nhất và poster của một trang task")
public class TaskMediaSummaryController {

    private final TaskMediaSummaryService taskMediaSummaryService;
    private final xyz.hustlytasker.review.service.ProjectProgressService projectProgressService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/projects/{clientId}/progress")
    @Operation(summary = "VX-E10: project progress — each live task counts once; a completed task 1; a parent the share of "
            + "its outputs the client approved. MEMBER+.")
    public ResponseEntity<ApiResponse<xyz.hustlytasker.review.dto.response.ProjectProgressResponse>> progress(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(projectProgressService.progress(userId, workspaceId, clientId)));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/tasks/media-summary")
    @Operation(summary = "Tóm tắt media cho tối đa 200 task (taskIds lặp lại hoặc phân tách bằng dấu phẩy). Task không có output "
            + "thì vắng mặt. Yêu cầu MEMBER+.")
    public ResponseEntity<ApiResponse<List<TaskMediaSummaryResponse>>> summarize(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(name = "taskIds", required = false) List<String> taskIds
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskMediaSummaryService.summarize(userId, workspaceId, taskIds)));
    }
}
