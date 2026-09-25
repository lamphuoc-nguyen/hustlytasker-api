package xyz.hustlytasker.mcp.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.security.CustomUserDetailsService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.config.McpProperties;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.time.Clock;

/**
 * Chain riêng cho {@code /api/mcp} (D-BG7-3), đứng TRƯỚC chain web (chain web không có {@code securityMatcher} và luôn
 * là chain cuối). Không cookie, không CSRF, không CORS (trình duyệt không có lý do gọi tới đây — preflight bị 401), không
 * session. Chỉ nhận token MCP; JWT web (cookie hay Bearer) không mở được chain này, và token MCP không mở được chain web
 * vì {@code JwtAuthenticationFilter} không nhận nó.
 */
@Configuration
public class McpSecurityConfig {

    public static final String ENDPOINT = "/api/mcp";

    @Bean
    @Order(1)
    public SecurityFilterChain mcpSecurityFilterChain(HttpSecurity http,
                                                      McpAccessTokenRepository tokenRepository,
                                                      CustomUserDetailsService userDetailsService,
                                                      ProfileAccessService profileAccessService,
                                                      EntitlementsService entitlementsService,
                                                      RateLimitService rateLimitService,
                                                      McpProperties properties,
                                                      ObjectMapper objectMapper,
                                                      Clock clock) throws Exception {
        McpTokenAuthenticationFilter tokenFilter = new McpTokenAuthenticationFilter(tokenRepository, userDetailsService,
                profileAccessService, entitlementsService, rateLimitService, properties, objectMapper, clock);
        http.securityMatcher(ENDPOINT, ENDPOINT + "/**")
                .csrf(c -> c.disable())
                .cors(c -> c.disable())
                .httpBasic(b -> b.disable())
                .formLogin(f -> f.disable())
                .logout(l -> l.disable())
                .requestCache(r -> r.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) ->
                                McpErrorWriter.unauthorized(response, objectMapper, false))
                        .accessDeniedHandler((request, response, ex) ->
                                McpErrorWriter.write(response, objectMapper, 403, ErrorCode.FORBIDDEN.getCode(),
                                        ErrorCode.FORBIDDEN.getMessage())))
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .addFilterBefore(tokenFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
