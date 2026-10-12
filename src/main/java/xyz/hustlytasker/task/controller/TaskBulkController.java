package xyz.hustlytasker.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.BulkTaskAssignRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskFolderRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskStatusRequest;
import xyz.hustlytasker.task.dto.request.BulkTaskUpdateRequest;
import xyz.hustlytasker.task.dto.response.TaskBulkResultResponse;
import xyz.hustlytasker.task.service.TaskBulkService;

// AF Giai đoạn F (N48 (3)). Ba route, không có bulk/delete: huỷ = bulk/status với "Đã huỷ" (D-AF-21).
@RestController
@RequiredArgsConstructor
@Tag(name = "Task Bulk API", description = "Thao tác hàng loạt trên task — mỗi task đi đúng đường lẻ, kết quả từng dòng")
public class TaskBulkController {

    private final TaskBulkService taskBulkService;

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/bulk/status")
    @Operation(summary = "Đổi trạng thái hàng loạt (≤200 task, yêu cầu ADMIN+). status \"Đã huỷ\" là xoá hàng loạt: task được lưu trữ và "
            + "khôi phục được từng task qua POST /tasks/{id}/restore")
    public ResponseEntity<ApiResponse<TaskBulkResultResponse>> updateStatus(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BulkTaskStatusRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskBulkService.updateStatus(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/bulk/assign")
    @Operation(summary = "Giao hàng loạt (≤200 task, yêu cầu ADMIN+). assigneeId null ⇒ thu hồi về chợ; mỗi task nhận thông báo như giao lẻ")
    public ResponseEntity<ApiResponse<TaskBulkResultResponse>> assign(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BulkTaskAssignRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskBulkService.assign(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/bulk/update")
    @Operation(summary = "Sửa thông tin hàng loạt (≤200 task, yêu cầu ADMIN+) — null = giữ nguyên; link sửa theo subfield trong `links`; "
            + "task thuộc kỳ lương đã đóng bỏ qua khi đổi tiền (1197/1348)")
    public ResponseEntity<ApiResponse<TaskBulkResultResponse>> update(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BulkTaskUpdateRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskBulkService.update(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/bulk/folder")
    @Operation(summary = "Xếp task vào thư mục project hàng loạt (≤200 task, yêu cầu ADMIN+). projectFolderId null ⇒ về cấp project; "
            + "thư mục phải cùng project với task (1366)")
    public ResponseEntity<ApiResponse<TaskBulkResultResponse>> setFolder(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody BulkTaskFolderRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskBulkService.setFolder(userId, workspaceId, request)));
    }

    @PostMapping("/api/v1/workspaces/{workspaceId}/tasks/bulk/period")
    @Operation(summary = "Payroll period: move tasks to one OPEN payroll period (≤200 tasks, OWNER/ADMIN). Per row: 1603 period not "
            + "found in the workspace, 1604 the target or the task's current period is not OPEN, 1128 version moved")
    public ResponseEntity<ApiResponse<TaskBulkResultResponse>> setPeriod(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody xyz.hustlytasker.task.dto.request.BulkTaskPeriodRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskBulkService.setPeriod(userId, workspaceId, request)));
    }
}
