package xyz.hustlytasker.auth.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import xyz.hustlytasker.common.util.IpUtil;

import java.io.IOException;

/**
 * Mặc định của Spring Security khi oauth2Login thất bại là redirect về {@code /login?error} —
 * URL đó không tồn tại trong API này (không có trang login server-side), nên người dùng sẽ rơi
 * vào 401/404 không đọc được thay vì quay lại frontend. Handler này redirect về đúng
 * {@code app.oauth2.redirect-uri} kèm {@code ?error=oauth2}, cùng đích với luồng thành công.
 *
 * <p>Không đưa message gốc của exception vào URL: nó có thể chứa chi tiết provider trả về, và
 * đây là dữ liệu đi thẳng vào trình duyệt. Chi tiết chỉ nằm ở log phía server.
 */
@Slf4j
@Component
public class OAuth2AuthenticationFailureHandler extends SimpleUrlAuthenticationFailureHandler {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    @Value("${app.oauth2.redirect-uri:http://localhost:3000/auth/oauth2/callback}")
    private String defaultRedirectUri;

    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException exception
    ) throws IOException {

        AUDIT_LOG.warn("event=LOGIN_FAIL_OAUTH2 ip={} reason={}",
                IpUtil.extractClientIp(request), exception.getClass().getSimpleName());
        log.warn("OAuth2 login failed", exception);

        // Session chỉ tồn tại để giữ authorization request qua vòng redirect (xem SecurityConfig);
        // luồng hỏng ở đây thì dọn luôn, đừng để lại session rỗng trên một app STATELESS.
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }

        String target = UriComponentsBuilder.fromUriString(defaultRedirectUri)
                .queryParam("error", "oauth2")
                .build()
                .toUriString();

        getRedirectStrategy().sendRedirect(request, response, target);
    }
}
