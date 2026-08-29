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

    // Từng có LEGACY_REFRESH_TOKEN_PATH = "/api/auth/refresh" + clearLegacyRefreshCookie():
    // cookie ở path cũ của các browser đăng nhập TRƯỚC lần deploy 2026-08-14 phải được xoá riêng,
    // nếu không 2 cookie cùng tên cùng tới /api/auth/refresh và bản path-hẹp thắng (RFC 6265).
    // Đã xoá 2026-08-29 (OPEN_ITEMS N2): cookie cũ có maxAge 7 ngày nên hạn cuối còn có thể tồn
    // tại là 2026-08-21 — quá hạn. Đừng thêm lại nếu không kèm một mốc deploy mới.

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
