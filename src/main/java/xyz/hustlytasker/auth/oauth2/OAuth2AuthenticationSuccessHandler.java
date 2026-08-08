package xyz.hustlytasker.auth.oauth2;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.auth.dto.response.AuthResponse;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;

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
        OAuth2User oAuth2User = (OAuth2User) authentication.getPrincipal();
        String email = oAuth2User.getAttribute("email");
        String ipAddress = xyz.hustlytasker.common.util.IpUtil.extractClientIp(request);
        String userAgent = request.getHeader("User-Agent");

        log.info("OAuth2 login successful for email: {}", email);

        // Perform login/session creation via AuthService using Google user credentials
        AuthResponse authResponse = authService.refresh(null, ClientType.WEB, ipAddress, userAgent);

        if (authResponse != null) {
            boolean isSecure = request.isSecure();
            cookieUtil.setAccessTokenCookie(response, authResponse.getAccessToken(), jwtUtil.getAccessTokenExpirationMs(), isSecure);
            cookieUtil.setRefreshTokenCookie(response, authResponse.getRefreshToken(), jwtUtil.getRefreshTokenExpirationMs(), isSecure);
        }

        getRedirectStrategy().sendRedirect(request, response, defaultRedirectUri);
    }
}
