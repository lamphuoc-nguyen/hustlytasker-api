package xyz.hustlytasker.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.auth.dto.request.UnlockUserRequest;
import xyz.hustlytasker.auth.dto.response.AdminUserResponse;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.service.UserAdminService;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.dto.response.PageResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.util.IpUtil;
import xyz.hustlytasker.user.entity.UserRole;

/** AF E2 — ADMIN hệ thống: guard {@code SystemAdminGuard} ở service, rate limit ghi 60/giờ (khuôn {@code BillingAdminController}). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Admin · Users", description = "AF E2: tìm user, khoá/mở khoá, gửi OTP đặt lại mật khẩu hộ")
public class UserAdminController {

    private static final String BASE = "/api/v1/admin/users";

    private final UserAdminService userAdminService;
    private final RateLimitService rateLimitService;

    @GetMapping(BASE)
    @Operation(summary = "Tìm user theo email/username/tên hiển thị (không phân biệt hoa thường); page từ 1, size kẹp 1..100")
    public ResponseEntity<ApiResponse<PageResponse<AdminUserResponse>>> search(
            @AuthenticationPrincipal(expression = "id") String userId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) UserRole role,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(ApiResponse.success(userAdminService.search(userId, q, role, page, size)));
    }

    @PostMapping(BASE + "/{targetUserId}/lock")
    @Operation(summary = "Khoá tài khoản: đá khỏi mọi thiết bị ngay; không khoá được ADMIN (1345); đã khoá ⇒ không đổi gì")
    public ResponseEntity<ApiResponse<AdminUserResponse>> lock(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String targetUserId) {
        requireWriteQuota(userId);
        return ResponseEntity.ok(ApiResponse.success(userAdminService.lock(userId, targetUserId)));
    }

    @PostMapping(BASE + "/{targetUserId}/unlock")
    @Operation(summary = "Mở khoá: role = body.role (USER|CLIENT) hoặc role trước khi khoá; không biết role cũ và không gửi ⇒ 1346")
    public ResponseEntity<ApiResponse<AdminUserResponse>> unlock(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String targetUserId,
            @RequestBody(required = false) UnlockUserRequest request) {
        requireWriteQuota(userId);
        UserRole role = request == null ? null : request.role();
        return ResponseEntity.ok(ApiResponse.success(userAdminService.unlock(userId, targetUserId, role)));
    }

    @PostMapping(BASE + "/{targetUserId}/password-reset")
    @Operation(summary = "Gửi OTP đặt lại mật khẩu tới email chính chủ; tài khoản đang khoá hoặc không có email ⇒ 1347")
    public ResponseEntity<ApiResponse<Void>> passwordReset(
            @AuthenticationPrincipal(expression = "id") String userId, @PathVariable String targetUserId,
            HttpServletRequest httpRequest) {
        requireWriteQuota(userId);
        userAdminService.triggerPasswordReset(userId, targetUserId, IpUtil.extractClientIp(httpRequest));
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    private void requireWriteQuota(String userId) {
        if (!rateLimitService.isSystemAdminWriteAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }
}
