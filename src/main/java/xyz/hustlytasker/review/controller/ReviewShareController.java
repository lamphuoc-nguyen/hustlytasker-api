package xyz.hustlytasker.review.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.review.dto.request.CreateShareLinkRequest;
import xyz.hustlytasker.review.dto.request.SetShareRevokedRequest;
import xyz.hustlytasker.review.dto.request.ShareLinkStateFilter;
import xyz.hustlytasker.review.dto.request.UpdateShareLinkRequest;
import xyz.hustlytasker.review.dto.response.ShareLinkListResponse;
import xyz.hustlytasker.review.dto.response.ShareLinkResponse;
import xyz.hustlytasker.review.service.SharesService;

/**
 * RV C5 + F — link {@code /r/[slug]} phía nhân viên: "Copy link khách" (class diagram F07 {@code POST assets-id-share}) và
 * CRUD link tuỳ ý ({@code createShareLink} / {@code setShareRevoked} của cùng diagram; danh sách/chi tiết/PATCH theo khuôn
 * Java). Không có {@code DELETE}: thu hồi là kill-switch, xem javadoc {@code SharesService}.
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

    @PostMapping("/api/v1/review/shares")
    @Operation(summary = "RV F1: tạo link /r/ chứa 1–20 asset của workspace. Mật khẩu cần SHARE_LINK_PROTECTION (1272) và "
            + "4–72 ký tự (1313); hạn phải ở tương lai (1312); asset không thuộc workspace ⇒ 1308. Mọi thành viên.")
    public ResponseEntity<ApiResponse<ShareLinkResponse>> create(
            @AuthenticationPrincipal(expression = "id") String userId,
            @Valid @RequestBody CreateShareLinkRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(sharesService.createShareLink(userId, request)));
    }

    @GetMapping("/api/v1/review/shares")
    @Operation(summary = "RV F2: danh sách link của workspace — state ALL|LIVE|REVOKED|EXPIRED (tính từ revokedAt/expiresAt), "
            + "lọc assetId, keyset cursor (1311 nếu hỏng), limit mặc định 50 kẹp [1,200]. Mọi thành viên, không đòi ACTIVE.")
    public ResponseEntity<ApiResponse<ShareLinkListResponse>> list(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam String workspaceId,
            @RequestParam(required = false, defaultValue = "ALL") ShareLinkStateFilter state,
            @RequestParam(required = false) String assetId,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false, defaultValue = "50") int limit
    ) {
        return ResponseEntity.ok(ApiResponse.success(
                sharesService.listShareLinks(userId, workspaceId, state, assetId, cursor, limit)));
    }

    @GetMapping("/api/v1/review/shares/{shareId}")
    @Operation(summary = "RV F3: chi tiết link + mục. Không có / workspace khác / không phải thành viên ⇒ 1308.")
    public ResponseEntity<ApiResponse<ShareLinkResponse>> get(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String shareId
    ) {
        return ResponseEntity.ok(ApiResponse.success(sharesService.getShareLink(userId, shareId)));
    }

    @PatchMapping("/api/v1/review/shares/{shareId}")
    @Operation(summary = "RV F4: sửa link — trường vắng giữ nguyên; password rỗng = gỡ, có = đặt (cổng gói + 4–72); "
            + "clearExpiresAt bỏ hạn. CAS rowVersion (1310). Đổi/gỡ mật khẩu vô hiệu mọi token mở khoá cũ (RV-9). "
            + "Người tạo hoặc admin (1309).")
    public ResponseEntity<ApiResponse<ShareLinkResponse>> update(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String shareId,
            @Valid @RequestBody UpdateShareLinkRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(sharesService.updateShareLink(userId, shareId, request)));
    }

    @PostMapping("/api/v1/review/shares/{shareId}/revoke")
    @Operation(summary = "RV F5: kill-switch — {revoked:true} thu hồi (khách thấy 'link không khả dụng' ngay), "
            + "{revoked:false} mở lại. Đã đúng trạng thái ⇒ 200 không đổi gì. Người tạo hoặc admin (1309).")
    public ResponseEntity<ApiResponse<ShareLinkResponse>> setRevoked(
            @AuthenticationPrincipal(expression = "id") String userId,
            @PathVariable String shareId,
            @RequestBody(required = false) SetShareRevokedRequest request
    ) {
        boolean revoked = request == null || !Boolean.FALSE.equals(request.getRevoked());
        return ResponseEntity.ok(ApiResponse.success(sharesService.setShareRevoked(userId, shareId, revoked)));
    }
}
