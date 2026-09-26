package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.CompleteUploadRequest;
import xyz.hustlytasker.review.dto.request.InitiateUploadRequest;
import xyz.hustlytasker.review.dto.response.InitiateUploadResponse;
import xyz.hustlytasker.review.dto.response.PlaybackTicketResponse;
import xyz.hustlytasker.review.dto.response.SignedUrlResponse;
import xyz.hustlytasker.review.dto.response.TaskReviewAssetResponse;
import xyz.hustlytasker.review.dto.response.UploadStatusResponse;
import xyz.hustlytasker.review.service.ReviewPlaybackService;
import xyz.hustlytasker.review.service.ReviewUploadService;

/**
 * 5 endpoint phía người dùng của F06 + endpoint phát vé xem.
 *
 * <p>Không endpoint nào ở đây nhận hay trả nội dung file. Server chỉ ký URL; trình duyệt tự PUT thẳng
 * lên R2. Đó là lý do {@code request_body max_size 50MB} trong Caddyfile vô hại với F06, và là bất
 * biến phải giữ trên một VPS 2GB.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Upload API", description = "F06: upload video/ảnh lên R2, nén qua Mux, phát vé xem")
public class ReviewUploadController {

    private final ReviewUploadService reviewUploadService;
    private final ReviewPlaybackService reviewPlaybackService;

    @PostMapping("/api/v1/review/uploads/initiate")
    @Operation(summary = "F06 C1: Mở phiên upload, trả về danh sách presigned URL để browser PUT thẳng lên R2. "
            + "Bắt buộc header Idempotency-Key; gửi lại cùng key sẽ KÝ LẠI url cho phiên cũ, không tạo phiên mới. "
            + "RV H2: đích tuỳ chọn folderId (trùng tên ⇒ version mới) HOẶC assetId (version mới, không tra tên; khác loại "
            + "video/ảnh ⇒ 409 1328); cả hai / kèm taskId ⇒ 1327; đích không có ⇒ 1314; taskId không thuộc workspace ⇒ TASK_NOT_FOUND.")
    public ResponseEntity<ApiResponse<InitiateUploadResponse>> initiateUpload(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody InitiateUploadRequest request
    ) {
        InitiateUploadResponse response =
                reviewUploadService.initiateUpload(userId, request, idempotencyKey, false);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/review/task-upload/initiate")
    @Operation(summary = "F06 C2: Như C1 nhưng để bàn giao sản phẩm cho một task — chỉ người ĐANG được giao "
            + "task đó mới gọi được (403 cho mọi lý do từ chối, không phân biệt).")
    public ResponseEntity<ApiResponse<InitiateUploadResponse>> initiateTaskUpload(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody InitiateUploadRequest request
    ) {
        InitiateUploadResponse response =
                reviewUploadService.initiateUpload(userId, request, idempotencyKey, true);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @PostMapping("/api/v1/review/uploads/{uploadSessionId}/complete")
    @Operation(summary = "F06 D1: Chốt upload. Claim atomic UPLOADING→UPLOADED rồi mới finalize trên R2; "
            + "R2 lỗi thì trạng thái quay về UPLOADING và trả 502 (không để version kẹt).")
    public ResponseEntity<ApiResponse<UploadStatusResponse>> completeUpload(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String uploadSessionId,
            @Valid @RequestBody CompleteUploadRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                reviewUploadService.completeUpload(userId, uploadSessionId, request)));
    }

    @PostMapping("/api/v1/review/uploads/{uploadSessionId}/abort")
    @Operation(summary = "F06 D2: Người dùng huỷ giữa chừng — huỷ multipart trên R2, version sang FAILED.")
    public ResponseEntity<ApiResponse<UploadStatusResponse>> abortUpload(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String uploadSessionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewUploadService.abortUpload(userId, uploadSessionId)));
    }

    @GetMapping("/api/v1/review/uploads/{uploadSessionId}")
    @Operation(summary = "F06 D3: Trạng thái phiên upload, để client poll mỗi 3s (tối đa 1h). "
            + "Cố ý KHÔNG trả muxPlaybackId — muốn xem thì gọi endpoint phát vé.")
    public ResponseEntity<ApiResponse<UploadStatusResponse>> getUploadStatus(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String uploadSessionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewUploadService.getUploadStatus(userId, uploadSessionId)));
    }

    @GetMapping("/api/v1/review/versions/{versionId}/playback")
    @Operation(summary = "F06 bước 6: Phát 'vé xem' ngắn hạn cho một version đã READY. Video trên Mux dùng "
            + "playback policy signed nên playbackId một mình không mở được — mỗi lượt xem cần một vé còn hạn.")
    public ResponseEntity<ApiResponse<PlaybackTicketResponse>> issuePlaybackTicket(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewPlaybackService.issueTicket(userId, versionId)));
    }

    @GetMapping("/api/v1/review/versions/{versionId}/view-url")
    @Operation(summary = "RV E4 (RV-23): URL xem ẢNH gốc trên R2, ký 15 phút — ảnh không đi qua Mux nên không có vé playback. "
            + "Video ⇒ 1307.")
    public ResponseEntity<ApiResponse<SignedUrlResponse>> issueViewUrl(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewPlaybackService.issueViewUrl(userId, versionId)));
    }

    @GetMapping("/api/v1/tasks/{taskId}/review-asset")
    @Operation(summary = "Asset review hiện tại của một task, nếu có — xem javadoc TaskReviewAssetResponse. "
            + "data=null nghĩa là task chưa có video nào được nộp (yêu cầu MEMBER+ của Workspace tương ứng). "
            + "VX-OUTPUTS-001: assetId (tùy chọn) mở đúng MỘT output của task thay vì bản nộp sau cùng của cả task")
    public ResponseEntity<ApiResponse<TaskReviewAssetResponse>> getReviewAssetForTask(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String taskId,
            @RequestParam(required = false) String assetId
    ) {
        return ResponseEntity.ok(
                ApiResponse.success(reviewUploadService.getReviewAssetForTask(userId, taskId, assetId)));
    }
}
