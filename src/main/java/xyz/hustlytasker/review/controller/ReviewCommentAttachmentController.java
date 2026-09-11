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
import xyz.hustlytasker.review.dto.request.InitiateCommentAttachmentRequest;
import xyz.hustlytasker.review.dto.response.InitiateCommentAttachmentResponse;
import xyz.hustlytasker.review.service.ReviewCommentService;

import java.net.URI;

/**
 * RV D6 — ảnh đính kèm comment. Byte không đi qua VPS: {@code initiate} phát vé PUT lên R2, {@code /raw} chuyển hướng
 * sang GET ký ngắn hạn (bất biến của {@code R2Storage}).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Comment Attachment API", description = "RV D6: ảnh đính kèm comment review")
public class ReviewCommentAttachmentController {

    private final ReviewCommentService reviewCommentService;

    @PostMapping("/api/v1/review/comment-attachments/initiate")
    @Operation(summary = "RV D6: vé PUT R2 (1 giờ) cho một ảnh ≤ 10MB (JPEG/PNG/WebP/GIF). Thành viên workspace ACTIVE; "
            + "100 lượt/giờ/người.")
    public ResponseEntity<ApiResponse<InitiateCommentAttachmentResponse>> initiate(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody InitiateCommentAttachmentRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(reviewCommentService.initiateAttachment(userId, request)));
    }

    @GetMapping("/api/v1/review/comment-attachments/{attachmentId}/raw")
    @Operation(summary = "RV D6: URL ổn định của ảnh đính kèm ⇒ 302 sang R2 ký 15 phút. Quyền kiểm lại qua comment → version.")
    public ResponseEntity<Void> raw(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String attachmentId
    ) {
        String url = reviewCommentService.resolveAttachmentRawUrl(userId, attachmentId);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url)).build();
    }
}
