package xyz.hustlytasker.auth.security;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import xyz.hustlytasker.auth.oauth2.CustomOAuth2UserService;
import xyz.hustlytasker.auth.oauth2.GoogleOAuth2ClientConfig;
import xyz.hustlytasker.auth.oauth2.OAuth2AuthenticationFailureHandler;
import xyz.hustlytasker.auth.oauth2.OAuth2AuthenticationSuccessHandler;

import java.util.ArrayList;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final CustomUserDetailsService customUserDetailsService;
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
    private final RestAccessDeniedHandler restAccessDeniedHandler;

    @Value("${app.cors.allowed-origins:http://localhost:3000,http://localhost:5173}")
    private List<String> allowedOrigins;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public DaoAuthenticationProvider authenticationProvider() {
        DaoAuthenticationProvider authProvider = new DaoAuthenticationProvider(customUserDetailsService);
        authProvider.setPasswordEncoder(passwordEncoder());
        return authProvider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authConfig) throws Exception {
        return authConfig.getAuthenticationManager();
    }

    /**
     * Các bean OAuth2 nhận qua **tham số method**, không phải field của class — bắt buộc, không
     * phải style. `OAuth2AuthenticationSuccessHandler` cần `AuthService`, mà `AuthServiceImpl`
     * cần `PasswordEncoder` — bean do chính class này định nghĩa. Inject qua constructor thì
     * `securityConfig` không dựng được trước khi `passwordEncoder` có, và Spring bỏ cuộc với
     * `BeanCurrentlyInCreationException` (cycle securityConfig → successHandler → authServiceImpl
     * → passwordEncoder → securityConfig). Nhận ở tham số method thì `securityConfig` đã tồn tại
     * xong xuôi khi chuỗi kia được resolve. Đây rất có thể là lý do lượt viết OAuth2 đầu tiên
     * dừng lại ở mức "viết bean, chưa wire".
     *
     * <p>{@code clientRegistrations} là ObjectProvider vì bean đó chỉ tồn tại khi
     * {@code app.oauth2.google.client-id} được set (xem {@link GoogleOAuth2ClientConfig}).
     * Không có credential → không có bean → không gắn oauth2Login, app vẫn boot bình thường.
     */
    @Bean
    public SecurityFilterChain filterChain(
            HttpSecurity http,
            ObjectProvider<ClientRegistrationRepository> clientRegistrations,
            CustomOAuth2UserService customOAuth2UserService,
            OAuth2AuthenticationSuccessHandler oAuth2SuccessHandler,
            OAuth2AuthenticationFailureHandler oAuth2FailureHandler
    ) throws Exception {
        boolean oauth2Enabled = clientRegistrations.getIfAvailable() != null;

        // Chỉ permitAll /oauth2/** khi thật sự có endpoint được map ở đó. Trước đây hai pattern
        // này permitAll vô điều kiện trong khi oauth2Login chưa từng được wire — mở sẵn bề mặt
        // cho một thứ không tồn tại (F01-4).
        List<String> publicPaths = new ArrayList<>(List.of(
                "/api/auth/**",
                "/api/mobile/auth/**",
                // F06 E1: Mux gọi vào bằng server-to-server, không có cookie/JWT nào cả. Xác thực ở
                // đây là chữ ký HMAC trên raw body (MuxSignatureVerifier), không phải Spring Security.
                // Path này BẮT BUỘC xuất hiện ở CẢ 2 chỗ: publicPaths và csrf.ignoringRequestMatchers
                // bên dưới. Thiếu vế CSRF thì Mux ăn 403 rỗng và người debug sẽ đi tìm lỗi ở tầng
                // webhook — đúng cái bẫy testJwtTampering_algNone của F01 đã dính.
                "/api/v1/webhooks/**",
                // F08 A6/B7: khách trên /r/[slug] không có cookie/JWT nào — xác thực là bearer token
                // riêng trong header (X-Guest-Token/X-Share-Unlock-Token), không phải Spring Security.
                // PHẢI xuất hiện ở CẢ 2 chỗ (publicPaths và csrf.ignoringRequestMatchers dưới) — thiếu
                // vế CSRF thì mọi POST của guest ăn 403 rỗng, đúng bẫy F06 E1 đã ghi.
                "/api/v1/review/share/**",
                // F09 B6: client portal. KHÔNG gộp chung pattern với /review/share/** ở trên — đó là
                // hai KHÔNG GIAN TOKEN tách biệt (ClientShareLink vs ShareLink), và một pattern chung
                // sẽ ngầm gợi ý rằng chúng thay thế được cho nhau. Cũng PHẢI có ở CẢ 2 chỗ, cùng lý do
                // đã ghi hai lần phía trên.
                "/api/v1/portal/share/**",
                // F12: link huỷ nhận email trong thư thông báo/digest. Người bấm nó có thể chưa đăng
                // nhập (hoặc đọc thư trên máy khác) — xác thực là JWT một-mục-đích trong chính token,
                // claim `purpose = notification-unsubscribe`, KHÔNG phải phiên đăng nhập. Đường dẫn
                // CHÍNH XÁC, không phải /api/v1/notifications/** — mọi route còn lại của module này
                // là dữ liệu riêng của từng người và phải qua JWT thường.
                // PHẢI có ở CẢ 2 chỗ (publicPaths và csrf.ignoringRequestMatchers dưới), đúng bẫy
                // F06 E1 / F08 A6 / F09 B6 đã ghi ba lần phía trên: thiếu vế CSRF thì POST huỷ nhận
                // ăn 403 rỗng và người debug đi tìm lỗi ở tầng token.
                "/api/v1/notifications/unsubscribe",
                // W5-C (2026-10-04): a client contact opens their PERSONAL invite link (token in the body) and opts out of
                // client emails. A third token space (ClientInvite / ClientContact), so exact paths of its own — not folded
                // into /review/share/** or /portal/share/**. Both lists, same trap as above.
                "/api/v1/client-invites/open",
                "/api/v1/client-contacts/unsubscribe",
                "/swagger-ui/**",
                "/swagger-ui.html",
                "/v3/api-docs/**"
        ));
        if (oauth2Enabled) {
            publicPaths.add("/login/oauth2/**");
            publicPaths.add("/oauth2/**");
        }

        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                        // CsrfTokenRequestAttributeHandler (mặc định trước đây) chỉ resolve CsrfToken khi có
                        // thứ gì đó đọc model attribute "_csrf" — đúng cho view render phía server (Thymeleaf),
                        // nhưng API REST thuần không bao giờ đọc nó, nên CookieCsrfTokenRepository không bao
                        // giờ ghi Set-Cookie: XSRF-TOKEN. Hệ quả: MỌI request đầu tiên của một trình duyệt
                        // sạch (chưa có cookie này) ăn 403 rỗng ("Không có quyền truy cập") trên MỌI
                        // POST/PUT/PATCH/DELETE không nằm trong ignoringRequestMatchers — vĩnh viễn, vì cookie
                        // không bao giờ được cấp để phá vòng lặp. .spa() (Spring Security 6.5+/7.x) ép resolve
                        // token trên MỌI request qua một filter sau CsrfFilter, đúng khuyến nghị chính thức
                        // cho backend REST/SPA thuần.
                        .spa()
                        .ignoringRequestMatchers(
                                // F06 E1 — xem giải thích ở publicPaths phía trên.
                                "/api/v1/webhooks/**",
                                // F08 A6/B7 — xem giải thích ở publicPaths phía trên.
                                "/api/v1/review/share/**",
                                // F09 B6 — xem giải thích ở publicPaths phía trên.
                                "/api/v1/portal/share/**",
                                // F12 — xem giải thích ở publicPaths phía trên.
                                "/api/v1/notifications/unsubscribe",
                                // W5-C — xem giải thích ở publicPaths phía trên.
                                "/api/v1/client-invites/open",
                                "/api/v1/client-contacts/unsubscribe",
                                "/api/mobile/**",
                                "/api/auth/login", 
                                "/api/auth/signup", 
                                "/api/auth/refresh", 
                                "/api/auth/forgot-password",
                                "/api/auth/verify-otp"
                        )
                )
                .cors(cors -> cors.configurationSource(request -> {
                    var corsConfig = new org.springframework.web.cors.CorsConfiguration();
                    corsConfig.setAllowedOrigins(allowedOrigins);
                    corsConfig.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
                    corsConfig.setAllowedHeaders(List.of("*"));
                    corsConfig.setAllowCredentials(true);
                    corsConfig.setMaxAge(3600L);
                    return corsConfig;
                }))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // F01-7: không có formLogin/httpBasic ⇒ mặc định Spring Security rơi về
                // Http403ForbiddenEntryPoint cho MỌI lỗi auth, kể cả "chưa có token" — trả 403
                // rỗng thay vì 401 + ApiResponse. Client (JWT 15 phút TTL) cần phân biệt được
                // "hãy refresh" (401) với "không có quyền" (403).
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(restAuthenticationEntryPoint)
                        .accessDeniedHandler(restAccessDeniedHandler)
                )
                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(contentType -> {})
                        .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                )
                .authorizeHttpRequests(auth -> auth
                        // ⚠️ PHẢI ĐỨNG TRƯỚC `publicPaths` — Spring Security khớp theo THỨ TỰ, dòng
                        // đầu tiên khớp là dòng quyết định. P5 gắn hai endpoint đóng vai vào
                        // `WebAuthController` (@RequestMapping("/api/auth")), tức chúng rơi thẳng
                        // vào pattern `/api/auth/**` của publicPaths và thành permitAll. Lúc đó thứ
                        // DUY NHẤT chặn một request nặc danh là `userDetails.getId()` ném NPE ⇒ 500
                        // — một tai nạn, không phải một guard.
                        //
                        // Guard phân quyền thật (chỉ UserRole.ADMIN) nằm ở AuthServiceImpl.impersonate;
                        // hai dòng dưới đây chỉ đảm bảo request phải ĐĂNG NHẬP trước khi tới được đó,
                        // để guard kia luôn có một người gọi có danh tính để soi.
                        .requestMatchers("/api/auth/impersonate", "/api/auth/impersonate/revert")
                            .authenticated()
                        .requestMatchers(publicPaths.toArray(String[]::new)).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll() // Basic actuator public
                        .requestMatchers("/actuator/**").hasRole("ADMIN") // Restrict sensitive actuator endpoints
                        .anyRequest().authenticated()
                )
                .authenticationProvider(authenticationProvider())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        if (oauth2Enabled) {
            // Lưu ý về STATELESS ở trên: OAuth2AuthorizationRequestRedirectFilter dùng
            // HttpSessionOAuth2AuthorizationRequestRepository, tức luồng này VẪN tạo một
            // HttpSession — chỉ sống đúng một vòng redirect Google rồi bị invalidate trong
            // success/failure handler. Chấp nhận được vì prod chạy một instance API (cùng giả
            // định đã ghi cho WorkspaceHardDeleteScheduler); nếu scale ra nhiều instance thì
            // cần sticky session hoặc một AuthorizationRequestRepository dựa trên cookie.
            http.oauth2Login(oauth2 -> oauth2
                    .userInfoEndpoint(userInfo -> userInfo.userService(customOAuth2UserService))
                    .successHandler(oAuth2SuccessHandler)
                    .failureHandler(oAuth2FailureHandler)
            );
        }

        return http.build();
    }
}
