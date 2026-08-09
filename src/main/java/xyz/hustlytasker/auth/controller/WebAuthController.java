package xyz.hustlytasker.auth.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import xyz.hustlytasker.auth.dto.request.*;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.dto.response.VerifyOtpResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.dto.response.ApiResponse;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class WebAuthController {

    private final AuthService authService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;

    @PostMapping("/signup")
    public ResponseEntity<ApiResponse<String>> signup(@Valid @RequestBody SignupRequest request, HttpServletRequest httpRequest) {
        String baseUrl = getBaseUrl(httpRequest);
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);

        authService.signup(request, ipAddress, baseUrl);

        return ResponseEntity.ok(ApiResponse.<String>builder()
                .code(200)
                .message("Đăng ký tài khoản thành công. Vui lòng kiểm tra email để xác thực.")
                .data("Verification email sent")
                .build());
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<Void>> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        String userAgent = httpRequest.getHeader("User-Agent");

        AuthResponse authResponse = authService.login(request, ClientType.WEB, ipAddress, userAgent);

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.setAccessTokenCookie(httpResponse, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(httpResponse, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đăng nhập thành công")
                .build());
    }

    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<Void>> refresh(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse
    ) {
        String refreshToken = cookieUtil.getCookieValue(httpRequest, CookieUtil.REFRESH_TOKEN_COOKIE).orElse(null);
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        String userAgent = httpRequest.getHeader("User-Agent");

        AuthResponse authResponse = authService.refresh(refreshToken, ClientType.WEB, ipAddress, userAgent);

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.setAccessTokenCookie(httpResponse, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(httpResponse, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Làm mới phiên đăng nhập thành công")
                .build());
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        String refreshToken = cookieUtil.getCookieValue(httpRequest, CookieUtil.REFRESH_TOKEN_COOKIE).orElse(null);
        String userId = userDetails != null ? userDetails.getId() : null;

        authService.logout(refreshToken, userId);

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.clearAuthCookies(httpResponse, isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đăng xuất thành công")
                .build());
    }

    @PostMapping("/logout-all-devices")
    public ResponseEntity<ApiResponse<Void>> logoutAllDevices(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse,
            @AuthenticationPrincipal CustomUserDetails userDetails
    ) {
        if (userDetails != null) {
            authService.logoutAllDevices(userDetails.getId());
        }

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.clearAuthCookies(httpResponse, isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đăng xuất khỏi tất cả thiết bị thành công")
                .build());
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        authService.forgotPassword(request);
        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Nếu email tồn tại trong hệ thống, mã OTP đã được gửi đến email của bạn.")
                .build());
    }

    @PostMapping("/verify-otp")
    public ResponseEntity<ApiResponse<VerifyOtpResponse>> verifyOtp(@Valid @RequestBody VerifyOtpRequest request) {
        VerifyOtpResponse response = authService.verifyOtp(request);
        return ResponseEntity.ok(ApiResponse.<VerifyOtpResponse>builder()
                .code(200)
                .message("Xác thực OTP thành công")
                .data(response)
                .build());
    }

    @PostMapping("/reset-password")
    public ResponseEntity<ApiResponse<Void>> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.resetPassword(request);
        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đặt lại mật khẩu thành công. Tất cả các phiên đăng nhập khác đã được đăng xuất.")
                .build());
    }

    @GetMapping("/verify-email")
    public ResponseEntity<ApiResponse<Void>> verifyEmail(@RequestParam("token") String token) {
        authService.verifyEmail(token);
        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Xác thực email thành công.")
                .build());
    }

    private String getBaseUrl(HttpServletRequest request) {
        String scheme = request.getScheme();
        String serverName = request.getServerName();
        int serverPort = request.getServerPort();
        if ((scheme.equals("http") && serverPort == 80) || (scheme.equals("https") && serverPort == 443)) {
            return scheme + "://" + serverName;
        }
        return scheme + "://" + serverName + ":" + serverPort;
    }

    // Temporary endpoint for testing GlobalExceptionHandler 500
    @GetMapping("/test-500")
    public ResponseEntity<Void> test500() {
        throw new RuntimeException("Cố tình gây lỗi để test 500 Exception Handler");
    }
}
