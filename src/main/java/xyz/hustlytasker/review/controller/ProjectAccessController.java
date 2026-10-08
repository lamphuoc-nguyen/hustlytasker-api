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
import xyz.hustlytasker.review.dto.response.ProjectAccessResponse;
import xyz.hustlytasker.review.service.ProjectAccessService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Review · Project access", description = "Velox: ai làm được gì trong một project — trả lời bằng chính guard của server")
public class ProjectAccessController {

    private final ProjectAccessService projectAccessService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/projects/{clientId}/access")
    @Operation(summary = "VX-R10: what each workspace member may do in this project — and, with taskId, on that one task. "
            + "Answered by TaskTransitionGuard and ReviewSendPolicy themselves. Workspace ADMIN+.")
    public ResponseEntity<ApiResponse<ProjectAccessResponse>> access(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @RequestParam(name = "taskId", required = false) String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(projectAccessService.access(userId, workspaceId, clientId, taskId)));
    }
}
