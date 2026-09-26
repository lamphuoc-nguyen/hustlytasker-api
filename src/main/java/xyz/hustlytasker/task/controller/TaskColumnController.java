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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.task.dto.request.CreateTaskColumnRequest;
import xyz.hustlytasker.task.dto.request.SetTaskColumnValueRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskColumnRequest;
import xyz.hustlytasker.task.dto.response.TaskColumnsResponse;
import xyz.hustlytasker.task.service.TaskColumnService;

@RestController
@RequiredArgsConstructor
@Tag(name = "Task · Custom columns", description = "Velox: cột tự đặt trên danh sách task của một project")
public class TaskColumnController {

    private static final String BASE = "/api/v1/workspaces/{workspaceId}/projects/{clientId}/task-columns";

    private final TaskColumnService taskColumnService;

    @GetMapping(BASE)
    @Operation(summary = "VX-TASK-COLUMN-MENU-001: cột tự đặt của project + toàn bộ giá trị dưới chúng (MEMBER+)")
    public ResponseEntity<ApiResponse<TaskColumnsResponse>> columns(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskColumnService.columns(userId, workspaceId, clientId)));
    }

    @PostMapping(BASE)
    @Operation(summary = "Thêm cột (Text | Number | Date | Link | Select | Checkbox). Kiểu cố định sau khi tạo. "
            + "Workspace ADMIN + agency ADMIN.")
    public ResponseEntity<ApiResponse<TaskColumnsResponse.ColumnView>> create(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateTaskColumnRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                taskColumnService.create(userId, workspaceId, clientId, request)));
    }

    @PatchMapping(BASE + "/{columnId}")
    @Operation(summary = "Đổi tên cột (và lựa chọn của Select). KHÔNG đổi được kiểu.")
    public ResponseEntity<ApiResponse<TaskColumnsResponse.ColumnView>> update(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String columnId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody UpdateTaskColumnRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskColumnService.update(userId, workspaceId, columnId, request)));
    }

    @DeleteMapping(BASE + "/{columnId}")
    @Operation(summary = "Xoá cột và mọi giá trị đã nhập dưới nó")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable String workspaceId,
            @PathVariable Integer clientId,
            @PathVariable String columnId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        taskColumnService.delete(userId, workspaceId, columnId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PutMapping("/api/v1/tasks/{taskId}/columns/{columnId}")
    @Operation(summary = "Đặt giá trị của một task cho một cột; value rỗng = xoá giá trị. Workspace ADMIN của task.")
    public ResponseEntity<ApiResponse<Void>> setValue(
            @PathVariable String taskId,
            @PathVariable String columnId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody SetTaskColumnValueRequest request
    ) {
        taskColumnService.setValue(userId, taskId, columnId, request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
