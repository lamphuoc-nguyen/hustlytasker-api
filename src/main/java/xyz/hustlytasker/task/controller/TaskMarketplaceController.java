package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.ClaimTaskRequest;
import xyz.hustlytasker.task.dto.request.ReturnTaskRequest;
import xyz.hustlytasker.task.dto.response.TaskListItemResponse;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.service.TaskMarketplaceService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task Marketplace API", description = "F05: phiên chợ task — danh sách/claim/trả task")
public class TaskMarketplaceController {

    private final TaskMarketplaceService taskMarketplaceService;

    @GetMapping("/api/v1/workspaces/{workspaceId}/marketplace/tasks")
    @Operation(summary = "F05 C1: Liệt kê task đang chờ nhận trên phiên chợ, phân trang (yêu cầu MEMBER+). " +
            "Phiên chợ đóng trả về danh sách rỗng, không phải lỗi.")
    public ResponseEntity<ApiResponse<Page<TaskListItemResponse>>> getMarketplaceTasks(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            Pageable pageable
    ) {
        // BE-SAL (D2): never ordered by pay or price — the order would rank masked figures (400 for every caller).
        Page<TaskListItemResponse> response = taskMarketplaceService.getMarketplaceTasks(userId, workspaceId,
                xyz.hustlytasker.task.util.TaskFieldMasker.requireNoMoneySort(pageable));
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/tasks/{taskId}/claim")
    @Operation(summary = "F05 D1: Tự nhận 1 task đang chờ giao trên phiên chợ (yêu cầu MEMBER+, CAS version)")
    public ResponseEntity<ApiResponse<TaskResponse>> claimTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ClaimTaskRequest request
    ) {
        TaskResponse response = taskMarketplaceService.claimTask(userId, taskId, request.getVersion());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/tasks/{taskId}/return")
    @Operation(summary = "F05 E1: Trả task đã claim từ phiên chợ về lại phiên chợ, trong 10 phút kể từ lúc nhận")
    public ResponseEntity<ApiResponse<TaskResponse>> returnTask(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ReturnTaskRequest request
    ) {
        TaskResponse response = taskMarketplaceService.returnTask(userId, taskId, request.getVersion());
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
