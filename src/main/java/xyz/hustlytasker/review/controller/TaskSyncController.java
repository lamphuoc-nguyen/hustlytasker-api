package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.TaskStatusFlipResponse;
import xyz.hustlytasker.review.service.TaskSyncService;

/** F07 C2 (duyệt & gửi khách) + C3 (editor xác nhận đã sửa) + RV C1 (chốt phiên feedback) + RV C2 (xác nhận Hoàn tất). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Task Sync API", description = "F07: đồng bộ Task.status theo hành động review")
public class TaskSyncController {

    private final TaskSyncService taskSyncService;

    @PostMapping("/api/v1/review/assets/{assetId}/approve-send")
    @Operation(summary = "F07 C2 (#14-33): admin duyệt và gửi video cho khách — Task.status → "
            + "\"Đã gửi video (khách)\", sinh/dùng lại link /r/[slug]. expectedVersionId (tuỳ chọn): bản đang xem — head đã "
            + "đổi thì 409 1565 thay vì gửi một bản chưa ai duyệt (spec v2 R5).")
    public ResponseEntity<ApiResponse<TaskStatusFlipResponse>> approveAndSendToClient(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId,
            @RequestParam(required = false) String expectedVersionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                taskSyncService.approveAndSendToClient(userId, assetId, expectedVersionId)));
    }

    @PostMapping("/api/v1/review/assets/{assetId}/confirm-fix")
    @Operation(summary = "F07 C3 (#34-43): admin hoặc assignee xác nhận đã sửa xong feedback — "
            + "Task.status → \"Đã sửa feedback (nội bộ/khách)\" tuỳ vòng feedback đang mở.")
    public ResponseEntity<ApiResponse<TaskStatusFlipResponse>> confirmFixDone(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskSyncService.confirmFixDone(userId, assetId)));
    }

    @PostMapping("/api/v1/review/assets/{assetId}/feedback-done")
    @Operation(summary = "RV C1 (state F07 F8): admin chốt phiên feedback nội bộ — Task.status từ "
            + "\"Đã nộp video (nội bộ)\" hoặc \"Đã sửa feedback (nội bộ)\" → \"Đang sửa feedback (nội bộ)\".")
    public ResponseEntity<ApiResponse<TaskStatusFlipResponse>> markFeedbackDone(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskSyncService.markFeedbackDone(userId, assetId)));
    }

    @PostMapping("/api/v1/review/tasks/{taskId}/confirm-complete")
    @Operation(summary = "RV C2 (state F07 confirmTaskHoanTat): admin xác nhận Hoàn tất khi task có asset ở status "
            + "'Hoàn tất' và task đang ở A2/A5. Task đã Hoàn tất ⇒ trả trạng thái hiện tại, không làm gì thêm.")
    public ResponseEntity<ApiResponse<TaskStatusFlipResponse>> confirmTaskComplete(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String taskId
    ) {
        return ResponseEntity.ok(ApiResponse.success(taskSyncService.confirmTaskComplete(userId, taskId)));
    }
}
