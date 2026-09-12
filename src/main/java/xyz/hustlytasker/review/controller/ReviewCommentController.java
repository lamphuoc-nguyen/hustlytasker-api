package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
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
import xyz.hustlytasker.review.dto.request.AddReactionRequest;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.request.EditCommentRequest;
import xyz.hustlytasker.review.dto.response.CommentDeleteResponse;
import xyz.hustlytasker.review.dto.response.CommentReactionResponse;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.service.ReviewCommentService;

import java.util.List;

/**
 * F07 C1c: comment theo timecode (sequence #1-13) + RV C4: resolve / mở lại comment gốc + RV D4/D5: sửa, xoá, reaction.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Comment API", description = "F07: comment theo timecode trên một ReviewVersion")
public class ReviewCommentController {

    private final ReviewCommentService reviewCommentService;

    @GetMapping("/api/v1/review/versions/{versionId}/comments")
    @Operation(summary = "F07 msg#2-6: danh sách comment nội bộ của một version, mới nhất trước, kèm ảnh đính kèm và reaction.")
    public ResponseEntity<ApiResponse<List<CommentResponse>>> listComments(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.listComments(userId, versionId)));
    }

    @GetMapping("/api/v1/review/versions/{versionId}/client-comments")
    @Operation(summary = "Comment của khách (từ link /r/) trên một version, cũ nhất trước — danh sách riêng với comment nội bộ. "
            + "Nhân viên trả lời một comment của khách thì reply cũng công khai trên link.")
    public ResponseEntity<ApiResponse<List<CommentResponse>>> listClientComments(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.listClientComments(userId, versionId)));
    }

    @PostMapping("/api/v1/review/versions/{versionId}/comments")
    @Operation(summary = "F07 msg#8-13: tạo comment mới — cần một trong body/annotation/attachments (1294); mốc thời gian "
            + "trong độ dài video (1295); parentId phải là comment gốc sống cùng version (1296); 409 nếu version chưa READY.")
    public ResponseEntity<ApiResponse<CommentResponse>> createComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId,
            @Valid @RequestBody CreateCommentRequest request
    ) {
        CommentResponse response = reviewCommentService.createComment(userId, versionId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    @PatchMapping("/api/v1/review/comments/{commentId}")
    @Operation(summary = "RV D4: sửa nội dung — chỉ tác giả (1301).")
    public ResponseEntity<ApiResponse<CommentResponse>> editComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId,
            @Valid @RequestBody EditCommentRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.editComment(userId, commentId, request)));
    }

    @DeleteMapping("/api/v1/review/comments/{commentId}")
    @Operation(summary = "RV D4: xoá mềm — tác giả hoặc admin (1302). Xoá comment gốc kéo theo mọi reply còn sống.")
    public ResponseEntity<ApiResponse<CommentDeleteResponse>> deleteComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.deleteComment(userId, commentId)));
    }

    @PostMapping("/api/v1/review/comments/{commentId}/resolve")
    @Operation(summary = "RV C4 (class F07 setResolved): đánh dấu comment GỐC đã xử lý. Đã resolve rồi thì giữ "
            + "người/giờ resolve đầu tiên (Q-RV-7). Reply ⇒ 1293.")
    public ResponseEntity<ApiResponse<CommentResponse>> resolveComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.resolveComment(userId, commentId)));
    }

    @DeleteMapping("/api/v1/review/comments/{commentId}/resolve")
    @Operation(summary = "RV C4: mở lại comment gốc đã resolve. Chưa resolve thì trả nguyên trạng.")
    public ResponseEntity<ApiResponse<CommentResponse>> reopenComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.reopenComment(userId, commentId)));
    }

    @PostMapping("/api/v1/review/comments/{commentId}/reactions")
    @Operation(summary = "RV D5 (class F07 addReaction): thêm một emoji — bấm lại cùng emoji là no-op. Emoji rác ⇒ 1303.")
    public ResponseEntity<ApiResponse<List<CommentReactionResponse>>> addReaction(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId,
            @Valid @RequestBody AddReactionRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.addReaction(userId, commentId, request)));
    }

    @DeleteMapping("/api/v1/review/comments/{commentId}/reactions/{emoji}")
    @Operation(summary = "RV D5: gỡ reaction của chính mình. Không có thì trả nguyên trạng.")
    public ResponseEntity<ApiResponse<List<CommentReactionResponse>>> removeReaction(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String commentId,
            @PathVariable String emoji
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.removeReaction(userId, commentId, emoji)));
    }
}
