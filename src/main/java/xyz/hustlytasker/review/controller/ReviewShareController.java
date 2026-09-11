package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.response.ShareLinkResponse;
import xyz.hustlytasker.review.service.SharesService;

/**
 * RV C5 — link {@code /r/[slug]} phía nhân viên. Ở Giai đoạn C chỉ có "Copy link khách" (class diagram F07
 * {@code POST assets-id-share}); tạo/sửa/thu hồi/xoá link tuỳ ý thuộc Giai đoạn F.
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Review Share API", description = "RV: link chia sẻ /r/ cho nhân viên")
public class ReviewShareController {

    private final SharesService sharesService;

    @PostMapping("/api/v1/review/assets/{assetId}/share")
    @Operation(summary = "RV C5: 'Copy link khách' — link CLIENT_BOARD của task chứa asset (cùng link approve-send gửi "
            + "khách), tạo nếu chưa có. Mọi thành viên workspace.")
    public ResponseEntity<ApiResponse<ShareLinkResponse>> copyClientLink(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String assetId
    ) {
        return ResponseEntity.ok(ApiResponse.success(sharesService.getOrCreateClientBoardForAsset(userId, assetId)));
    }
}
