package xyz.hustlytasker.auth.security;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * BG7-F2 (2026-09-25): {@link JwtAuthenticationFilter} là {@code @Component} ⇒ Boot tự đăng ký nó thêm một lần nữa thành
 * servlet filter TOÀN CỤC, chạy sau {@code springSecurityFilterChain} trên mọi path. Với chain web điều đó vô hại — filter
 * đã chạy trong chain nên bản servlet luôn bị cờ "already filtered" của {@code OncePerRequestFilter} bỏ qua. Nhưng với chain
 * không chứa nó ({@code /api/mcp}), bản servlet chạy thật và GHI ĐÈ Authentication bằng cookie đăng nhập web: token MCP của
 * A + cookie của B ⇒ SecurityContext mang B (đo được: {@code McpEndpointIntegrationTest.aWebLoginCookieNeverOverridesTheTokenOwner}).
 *
 * <p>Tắt bản đăng ký servlet; filter chỉ còn chạy ở nơi {@code SecurityConfig} gắn nó. Hành vi mọi path hiện có không đổi.
 */
@Configuration
public class JwtFilterRegistrationConfig {

    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterServletRegistration(JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
