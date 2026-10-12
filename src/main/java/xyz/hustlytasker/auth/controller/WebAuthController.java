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
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class WebAuthController {

    private final AuthService authService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;
    private final RateLimitService rateLimitService;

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
        // QA VQ-08: the access token's own sign-in (claim `sid`) is ended too, even if the refresh cookie is gone.
        String accessSessionId = userDetails != null ? userDetails.getSessionId() : null;

        authService.logout(refreshToken, userId, accessSessionId);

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
            // r3-final: during an impersonation this is refused (1252) — it would sign the victim out of every device.
            authService.logoutAllDevices(userDetails.getId(), userDetails.getImpersonatorId());
        }

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.clearAuthCookies(httpResponse, isSecure);

        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Đăng xuất khỏi tất cả thiết bị thành công")
                .build());
    }

    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request, HttpServletRequest httpRequest) {
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        authService.forgotPassword(request, ipAddress);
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

    @PostMapping("/impersonate")
    public ResponseEntity<ApiResponse<Void>> impersonate(
            @Valid @RequestBody ImpersonateRequest request,
            @AuthenticationPrincipal CustomUserDetails userDetails,
            HttpServletRequest httpRequest,
            HttpServletResponse response
    ) {
        // P5 MỤC 5 — trần TRƯỚC cả guard phân quyền (đọc theo NGƯỜI GỌI, chưa biết có phải ADMIN hay
        // không): nếu không, một USER thường spam endpoint này vẫn tiêu quota kiểm ADMIN vô hạn lần.
        if (!rateLimitService.isImpersonateAllowed(userDetails.getId())) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        // Guard phân quyền (chỉ `UserRole.ADMIN`) nằm trong `AuthServiceImpl.impersonate`, KHÔNG ở
        // đây — toàn repo chưa có một `@PreAuthorize` nào, phân quyền luôn ở service. `SecurityConfig`
        // thêm một vòng `.authenticated()` cho hai đường dẫn này vì `/api/auth/**` vốn là permitAll.
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        // QA VQ-09: the admin's own sign-in (`sid`) bounds the impersonation session it starts.
        AuthResponse authResponse = authService.impersonate(request.getTargetUserId(), userDetails.getId(), ipAddress,
                userDetails.getSessionId());

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.setAccessTokenCookie(response, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(response, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);
        
        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Impersonation started")
                .build());
    }

    @PostMapping("/impersonate/revert")
    public ResponseEntity<ApiResponse<Void>> revertImpersonation(
            @AuthenticationPrincipal CustomUserDetails userDetails,
            HttpServletRequest httpRequest,
            HttpServletResponse response
    ) {
        String impersonatorId = userDetails.getImpersonatorId();
        if (impersonatorId == null) {
            return ResponseEntity.badRequest().body(ApiResponse.<Void>builder()
                    .code(400)
                    .message("Not currently impersonating anyone")
                    .build());
        }
        // Refresh token của CHÍNH phiên đóng vai đang thoát ra — service dùng nó để thu hồi đúng
        // session đó, cùng khuôn `logout()` ngay phía trên. KHÔNG đọc SecurityContext trong service.
        String impersonationRefreshToken = cookieUtil.getCookieValue(httpRequest, CookieUtil.REFRESH_TOKEN_COOKIE).orElse(null);
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(httpRequest);
        AuthResponse authResponse = authService.revertImpersonation(impersonatorId, impersonationRefreshToken, ipAddress,
                userDetails.getSessionId());

        boolean isSecure = httpRequest.isSecure();
        cookieUtil.setAccessTokenCookie(response, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(response, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);
        
        return ResponseEntity.ok(ApiResponse.<Void>builder()
                .code(200)
                .message("Impersonation reverted")
                .build());
    }
}
