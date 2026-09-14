package xyz.hustlytasker.auth.oauth2;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.util.ReflectionTestUtils;
import xyz.hustlytasker.auth.entity.ClientType;
import xyz.hustlytasker.auth.service.AuthService;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AF Giai đoạn E0 (D-AF-20) — Google đã xác thực xong, nhưng tài khoản nội bộ đang khoá.
 *
 * <p>{@code loginWithOAuth2} ném {@code AppException} từ BÊN TRONG success handler, tức sau khi Spring Security đã coi
 * luồng là thành công — failure handler không bao giờ được gọi. Để trần, exception đi ra filter chain thành một trang lỗi
 * của server thay vì quay về frontend. Handler phải tự dịch nó sang đúng đích mà
 * {@code OAuth2AuthenticationFailureHandler} dùng ({@code ?error=oauth2}), và không được đặt cookie nào.
 */
class OAuth2AuthenticationSuccessHandlerTest {

    private static final String REDIRECT = "http://localhost:3000/auth/oauth2/callback";

    @Test
    void aLockedAccount_isSentBackToTheFrontendWithTheOauthError_andGetsNoCookie() throws Exception {
        AuthService authService = mock(AuthService.class);
        CookieUtil cookieUtil = mock(CookieUtil.class);
        JwtUtil jwtUtil = mock(JwtUtil.class);
        when(authService.loginWithOAuth2(eq("u-locked"), eq(ClientType.WEB), any(), any()))
                .thenThrow(new AppException(ErrorCode.INVALID_CREDENTIALS));

        OAuth2AuthenticationSuccessHandler handler = new OAuth2AuthenticationSuccessHandler(authService, cookieUtil, jwtUtil);
        ReflectionTestUtils.setField(handler, "defaultRedirectUri", REDIRECT);

        DefaultOAuth2User google = new DefaultOAuth2User(
                AuthorityUtils.createAuthorityList("OAUTH2_USER"), Map.of("sub", "g-1"), "sub");
        TestingAuthenticationToken authentication =
                new TestingAuthenticationToken(new CustomOAuth2User(google, "u-locked"), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.onAuthenticationSuccess(request, response, authentication);

        assertThat(response.getRedirectedUrl()).isEqualTo(REDIRECT + "?error=oauth2");
        assertThat(response.getCookies()).isEmpty();
        verifyNoInteractions(cookieUtil);
    }
}
