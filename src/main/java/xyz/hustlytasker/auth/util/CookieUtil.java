package xyz.hustlytasker.auth.util;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

@Component
public class CookieUtil {

    public static final String ACCESS_TOKEN_COOKIE = "access_token";
    public static final String REFRESH_TOKEN_COOKIE = "refresh_token";

    // Refresh cookie phải tới được CẢ /api/auth/refresh lẫn /api/auth/logout — path càng
    // hẹp thì browser càng không gửi kèm, và logout mất luôn khả năng xác định session cần
    // revoke. Vẫn không lọt ra ngoài /api/auth, và SameSite=Strict + HttpOnly giữ nguyên.
    private static final String REFRESH_TOKEN_PATH = "/api/auth";

    // Path cũ của refresh cookie, trước khi mở rộng thành REFRESH_TOKEN_PATH. Browser của
    // user đã đăng nhập trước lần deploy này vẫn giữ cookie ở path cũ; nếu không xoá, cả 2
    // cookie cùng tên được gửi tới /api/auth/refresh và bản cũ (path cụ thể hơn nên đứng
    // trước theo RFC 6265) sẽ thắng — refresh hỏng cho tới khi cookie cũ hết hạn 7 ngày.
    // Có thể xoá hằng số này cùng toàn bộ clearLegacyRefreshCookie() sau ~7 ngày kể từ deploy.
    private static final String LEGACY_REFRESH_TOKEN_PATH = "/api/auth/refresh";

    public void setAccessTokenCookie(HttpServletResponse response, String accessToken, long maxAgeMs, boolean secure) {
        ResponseCookie cookie = ResponseCookie.from(ACCESS_TOKEN_COOKIE, accessToken)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofMillis(maxAgeMs))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void setRefreshTokenCookie(HttpServletResponse response, String refreshToken, long maxAgeMs, boolean secure) {
        clearLegacyRefreshCookie(response, secure);
        ResponseCookie cookie = ResponseCookie.from(REFRESH_TOKEN_COOKIE, refreshToken)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(REFRESH_TOKEN_PATH)
                .maxAge(Duration.ofMillis(maxAgeMs))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clearAuthCookies(HttpServletResponse response, boolean secure) {
        ResponseCookie accessCookie = ResponseCookie.from(ACCESS_TOKEN_COOKIE, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path("/")
                .maxAge(0)
                .build();

        ResponseCookie refreshCookie = ResponseCookie.from(REFRESH_TOKEN_COOKIE, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(REFRESH_TOKEN_PATH)
                .maxAge(0)
                .build();

        response.addHeader(HttpHeaders.SET_COOKIE, accessCookie.toString());
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie.toString());
        clearLegacyRefreshCookie(response, secure);
    }

    // Xoá cookie chỉ khớp khi name + domain + path trùng nhau, nên bản ở path cũ phải được
    // xoá riêng chứ không bị bản path mới ghi đè. Xem LEGACY_REFRESH_TOKEN_PATH.
    private void clearLegacyRefreshCookie(HttpServletResponse response, boolean secure) {
        ResponseCookie legacyCookie = ResponseCookie.from(REFRESH_TOKEN_COOKIE, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(LEGACY_REFRESH_TOKEN_PATH)
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, legacyCookie.toString());
    }

    public Optional<String> getCookieValue(HttpServletRequest request, String name) {
        if (request.getCookies() == null) {
            return Optional.empty();
        }
        return Arrays.stream(request.getCookies())
                .filter(cookie -> name.equals(cookie.getName()))
                .map(Cookie::getValue)
                .findFirst();
    }
}
