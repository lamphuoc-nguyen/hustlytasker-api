package xyz.hustlytasker.auth.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.dto.request.LoginRequest;
import xyz.hustlytasker.auth.dto.request.RefreshTokenRequest;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.common.dto.response.ApiResponse;

@RestController
@RequestMapping("/api/mobile/auth")
@RequiredArgsConstructor
public class MobileAuthController {

    private final AuthService authService;

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<AuthResponse>> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        String userAgent = httpRequest.getHeader("User-Agent");

        AuthResponse response = authService.login(request, ClientType.MOBILE, ipAddress, userAgent);

        return ResponseEntity.ok(ApiResponse.<AuthResponse>builder()
                .code(200)
                .message("Đăng nhập Mobile thành công")
                .data(response)
                .build());
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(
            @Valid @RequestBody RefreshTokenRequest request,
            HttpServletRequest httpRequest
    ) {
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        String userAgent = httpRequest.getHeader("User-Agent");

        AuthResponse response = authService.refresh(request.getRefreshToken(), ClientType.MOBILE, ipAddress, userAgent);

        return ResponseEntity.ok(ApiResponse.<AuthResponse>builder()
                .code(200)
                .message("Làm mới token Mobile thành công")
                .data(response)
                .build());
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @RequestBody(required = false) RefreshTokenRequest request,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        String refreshToken = request != null ? request.getRefreshToken() : null;
        String userId = userDetails != null ? userDetails.getId() : null;
        // QA VQ-08: the bearer token's own sign-in (claim `sid`) is ended too.
        String accessSessionId = userDetails != null ? userDetails.getSessionId() : null;

        authService.logout(refreshToken, userId, accessSessionId);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đăng xuất Mobile thành công")
                .build());
    }
}
