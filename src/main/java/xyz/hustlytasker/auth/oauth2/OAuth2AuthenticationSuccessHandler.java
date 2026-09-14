package xyz.hustlytasker.auth.oauth2;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;

@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2AuthenticationSuccessHandler extends SimpleUrlAuthenticationSuccessHandler {

    private final AuthService authService;
    private final CookieUtil cookieUtil;
    private final JwtUtil jwtUtil;

    @Value("${app.oauth2.redirect-uri:http://localhost:3000/auth/oauth2/callback}")
    private String defaultRedirectUri;

    @Override
    public void onAuthenticationSuccess(
            HttpServletRequest request,
            HttpServletResponse response,
            Authentication authentication
    ) throws IOException, ServletException {

        CustomOAuth2User principal = (CustomOAuth2User) authentication.getPrincipal();
        String userId = principal.getUserId();
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(request);
        String userAgent = request.getHeader("User-Agent");

        AuthResponse authResponse;
        try {
            authResponse = authService.loginWithOAuth2(userId, ClientType.WEB, ipAddress, userAgent);
        } catch (AppException ex) {
            // AF E0 (D-AF-20): Google đã xác thực xong nhưng tài khoản nội bộ đang khoá. Lỗi ném từ BÊN TRONG success
            // handler nên failure handler không bao giờ chạy — để trần thì nó thành trang lỗi của server. Về đúng đích
            // của OAuth2AuthenticationFailureHandler, không cookie, không lộ lý do trong URL.
            log.warn("OAuth2 login refused for userId {}: {}", userId, ex.getErrorCode());
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
            String target = UriComponentsBuilder.fromUriString(defaultRedirectUri)
                    .queryParam("error", "oauth2")
                    .build()
                    .toUriString();
            getRedirectStrategy().sendRedirect(request, response, target);
            return;
        }
        log.info("OAuth2 login successful for userId: {}", userId);

        // isSecure phụ thuộc server.forward-headers-strategy=framework trên prod (TLS terminate ở
        // Caddy) — cùng cơ chế WebAuthController dùng, xem application-prod.yml.
        boolean isSecure = request.isSecure();
        cookieUtil.setAccessTokenCookie(response, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
        cookieUtil.setRefreshTokenCookie(response, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);

        // Session chỉ được tạo để giữ authorization request qua vòng redirect tới Google. Xong
        // handshake là bỏ: từ đây trở đi phiên nằm hoàn toàn trong cookie JWT/refresh token, đúng
        // như luồng login thường (SessionCreationPolicy.STATELESS).
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }

        getRedirectStrategy().sendRedirect(request, response, defaultRedirectUri);
    }
}