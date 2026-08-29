package xyz.hustlytasker.portal.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.portal.dto.request.AssignTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.CreateTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.EditTaskCommentRequest;
import xyz.hustlytasker.portal.dto.request.ToggleReactionRequest;
import xyz.hustlytasker.portal.dto.response.MentionTargetResponse;
import xyz.hustlytasker.portal.dto.response.StaffCommentResponse;
import xyz.hustlytasker.portal.dto.response.TaskFeedItemResponse;
import xyz.hustlytasker.portal.service.TaskCommentActionsService;

import java.util.List;
import java.util.Map;

/**
 * F11 Giai đoạn C — nửa NHÂN VIÊN của tính năng bình luận cấp Task (cluster 1 của sequence, msg 1-24).
 * Tách riêng khỏi {@link PortalController}, vốn CHỈ phục vụ khách ẩn danh qua {@code /share/{token}}.
 * Xác thực bằng JWT thường (cùng khuôn {@code TaskController}/{@code TaskMarketplaceController}), không
 * phải token chia sẻ.
 *
 * <p>Hành động cấp bình luận ({@code edit}/{@code delete}/{@code reactions}/{@code assign}/
 * {@code resolve}/{@code reopen}) không mang {@code taskId} trên đường dẫn — {@code commentId} tự thân
 * đã đủ để tra ra {@code taskId} thật của nó rồi xác thực quyền truy cập Task đó qua
 * {@code TaskAccessGuard}, đúng khuôn {@code ClientCommentServiceImpl.toggleReaction} (F09) đã dùng: tin
 * khoá ngoại đọc RA TỪ chính hàng dữ liệu, không tin một tham số đường dẫn thứ hai có thể lệch với nó.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Task Comment API", description = "F11: bình luận + action item cấp Task, phía NHÂN VIÊN")
public class TaskCommentController {

    private final TaskCommentActionsService taskCommentActionsService;

    @GetMapping("/api/v1/tasks/{taskId}/comments")
    @Operation(summary = "F11: Feed hoạt động của Task — gộp bình luận (INTERNAL lẫn CLIENT) và sự kiện hệ thống (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<List<TaskFeedItemResponse>>> getTaskActivityFeed(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        List<TaskFeedItemResponse> response = taskCommentActionsService.getTaskActivityFeed(userId, taskId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/tasks/{taskId}/comments")
    @Operation(summary = "F11: Đăng một bình luận NHÂN VIÊN lên Task, chọn tường minh visibility (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> createComment(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateTaskCommentRequest request
    ) {
        StaffCommentResponse response = taskCommentActionsService.create(userId, taskId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PatchMapping("/api/v1/comments/{commentId}")
    @Operation(summary = "F11: Sửa nội dung một bình luận — chỉ tác giả (visibility bất biến sau khi tạo)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> editComment(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody EditTaskCommentRequest request
    ) {
        StaffCommentResponse response = taskCommentActionsService.edit(userId, commentId, request);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @DeleteMapping("/api/v1/comments/{commentId}")
    @Operation(summary = "F11: Xoá mềm một bình luận — tác giả hoặc ADMIN+ của workspace")
    public ResponseEntity<ApiResponse<Void>> deleteComment(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        taskCommentActionsService.delete(userId, commentId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @PostMapping("/api/v1/comments/{commentId}/reactions")
    @Operation(summary = "F11: Bật/tắt một emoji reaction của chính mình trên một bình luận (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> toggleReaction(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody ToggleReactionRequest request
    ) {
        StaffCommentResponse response = taskCommentActionsService.toggleReaction(userId, commentId, request.getEmoji());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/comments/{commentId}/assign")
    @Operation(summary = "F11: Giao/bỏ giao action item của một bình luận — assigneeUserId=null nghĩa là bỏ giao (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> assignComment(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestBody AssignTaskCommentRequest request
    ) {
        StaffCommentResponse response = taskCommentActionsService.assign(userId, commentId, request.getAssigneeUserId());
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/comments/{commentId}/resolve")
    @Operation(summary = "F11: Đánh dấu action item của một bình luận đã xử lý xong (yêu cầu action item đang mở)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> resolveComment(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        StaffCommentResponse response = taskCommentActionsService.resolve(userId, commentId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/comments/{commentId}/reopen")
    @Operation(summary = "F11: Mở lại một action item đã xử lý (yêu cầu action item đang ở trạng thái đã xử lý)")
    public ResponseEntity<ApiResponse<StaffCommentResponse>> reopenComment(
            @PathVariable String commentId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        StaffCommentResponse response = taskCommentActionsService.reopen(userId, commentId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/tasks/{taskId}/comments/read")
    @Operation(summary = "F11: Đánh dấu đã đọc toàn bộ feed bình luận của Task tại thời điểm gọi (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<Void>> markCommentsRead(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId
    ) {
        taskCommentActionsService.markRead(userId, taskId);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @GetMapping("/api/v1/tasks/{taskId}/comments/mentions")
    @Operation(summary = "F11: Tìm ứng viên @mention trong workspace của Task, loại role=CLIENT (HT-026) (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<List<MentionTargetResponse>>> getMentionTargets(
            @PathVariable String taskId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false, defaultValue = "") String q
    ) {
        List<MentionTargetResponse> response = taskCommentActionsService.mentionTargets(userId, taskId, q);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @GetMapping("/api/v1/workspaces/{workspaceId}/comments/unread-counts")
    @Operation(summary = "F11: Số bình luận chưa đọc cho N task trong 1 workspace, một round-trip (yêu cầu MEMBER+)")
    public ResponseEntity<ApiResponse<Map<String, Long>>> getUnreadCounts(
            @PathVariable String workspaceId,
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam List<String> taskIds
    ) {
        Map<String, Long> response = taskCommentActionsService.unreadCounts(userId, workspaceId, taskIds);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
