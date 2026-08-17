package xyz.hustlytasker.auth.oauth2;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;

/**
 * Đăng ký Google client cho luồng oauth2Login.
 *
 * <p>KHÔNG dùng {@code spring.security.oauth2.client.registration.google.*} của Boot: Boot
 * validate client-id ngay lúc bind ({@code "Client id must not be empty"}), nên chỉ cần khai
 * báo block đó trong yml là app **không boot được** khi chưa có credential thật. Ở đây
 * credential là tuỳ chọn — bean này chỉ tồn tại khi {@code app.oauth2.google.client-id} có
 * giá trị không rỗng, và {@link xyz.hustlytasker.auth.security.SecurityConfig} chỉ gắn
 * {@code oauth2Login} vào filter chain khi bean này có mặt. Không set env var → app chạy y
 * như trước, không mở endpoint OAuth2 nào.
 *
 * <p>Đổi lại, khi đã set client-id mà thiếu client-secret thì fail-fast ngay lúc boot: một
 * registration nửa vời chỉ lộ ra ở lần đăng nhập Google đầu tiên trên prod, tệ hơn nhiều so
 * với việc container không lên.
 */
@Slf4j
@Configuration
@ConditionalOnExpression("!'${app.oauth2.google.client-id:}'.isBlank()")
public class GoogleOAuth2ClientConfig {

    public static final String REGISTRATION_ID = "google";

    @Bean
    public ClientRegistrationRepository clientRegistrationRepository(
            @Value("${app.oauth2.google.client-id}") String clientId,
            @Value("${app.oauth2.google.client-secret:}") String clientSecret
    ) {
        if (clientSecret.isBlank()) {
            throw new IllegalStateException(
                    "app.oauth2.google.client-id đã được set nhưng thiếu app.oauth2.google.client-secret "
                            + "(GOOGLE_CLIENT_SECRET). Set cả hai để bật Google login, hoặc bỏ cả hai để tắt.");
        }

        // scope KHÔNG có "openid" — cố ý, không phải bỏ sót. CommonOAuth2Provider.GOOGLE mặc
        // định là "openid, profile, email"; có "openid" thì Spring Security chuyển sang nhánh
        // OIDC và gọi OidcUserService, tức CustomOAuth2UserService (extends DefaultOAuth2UserService,
        // chỉ được gọi ở nhánh OAuth2 thuần) sẽ không bao giờ chạy — kèm theo đó là guard chống
        // account pre-hijacking bên trong nó. CustomOAuth2User cũng chỉ implement OAuth2User chứ
        // không phải OidcUser, nên success handler sẽ ClassCastException. Bỏ "openid" giữ luồng ở
        // nhánh OAuth2 thuần: userinfo endpoint của Google vẫn trả đủ sub/email/email_verified/
        // name/picture mà CustomOAuth2UserService cần. OAuth2LoginScopeTest pin lại quyết định này.
        ClientRegistration google = CommonOAuth2Provider.GOOGLE.getBuilder(REGISTRATION_ID)
                .clientId(clientId)
                .clientSecret(clientSecret)
                .scope("profile", "email")
                .build();

        log.info("Google OAuth2 login enabled (registrationId={}, redirectUri={})",
                REGISTRATION_ID, google.getRedirectUri());

        return new InMemoryClientRegistrationRepository(google);
    }
}
