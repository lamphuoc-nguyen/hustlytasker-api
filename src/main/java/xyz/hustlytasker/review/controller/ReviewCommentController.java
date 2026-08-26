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
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.CreateCommentRequest;
import xyz.hustlytasker.review.dto.response.CommentResponse;
import xyz.hustlytasker.review.service.ReviewCommentService;

import java.util.List;

/** F07 C1c: comment theo timecode (sequence #1-13). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Comment API", description = "F07: comment theo timecode trên một ReviewVersion")
public class ReviewCommentController {

    private final ReviewCommentService reviewCommentService;

    @GetMapping("/api/v1/review/versions/{versionId}/comments")
    @Operation(summary = "F07 msg#2-6: danh sách comment nội bộ của một version, mới nhất trước.")
    public ResponseEntity<ApiResponse<List<CommentResponse>>> listComments(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId
    ) {
        return ResponseEntity.ok(ApiResponse.success(reviewCommentService.listComments(userId, versionId)));
    }

    @PostMapping("/api/v1/review/versions/{versionId}/comments")
    @Operation(summary = "F07 msg#8-13: tạo comment mới — 409 nếu version chưa READY.")
    public ResponseEntity<ApiResponse<CommentResponse>> createComment(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String versionId,
            @Valid @RequestBody CreateCommentRequest request
    ) {
        CommentResponse response = reviewCommentService.createComment(userId, versionId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }
}
