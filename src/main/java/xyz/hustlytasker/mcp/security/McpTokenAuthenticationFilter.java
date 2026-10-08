package xyz.hustlytasker.mcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.security.CustomUserDetailsService;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.config.McpProperties;
import xyz.hustlytasker.mcp.entity.McpAccessToken;
import xyz.hustlytasker.mcp.repository.McpAccessTokenRepository;
import xyz.hustlytasker.mcp.server.McpCaller;
import xyz.hustlytasker.mcp.util.McpTokens;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;

/**
 * Xác thực mọi request {@code /api/mcp} bằng token MCP (D-BG7-5). Chỉ nằm trong chain của {@code McpSecurityConfig}.
 *
 * <p>⚠️ Cố ý KHÔNG phải bean: một {@code Filter} là bean sẽ bị Boot đăng ký thêm thành servlet filter toàn cục và chạy trên
 * MỌI path, ngoài chain — đúng lỗi BG7-F2 của {@code JwtAuthenticationFilter}.
 *
 * <p>Thứ tự cổng: token (hash, chưa thu hồi, chưa hết hạn) → user (không khoá, {@code sessionVersion} khớp) → quyền trong
 * profile (còn {@code ProfileAccess} ≥ USER, profile ACTIVE) → gói ({@code MCP}, không LOCKED) → rate limit. Token/user/
 * quyền hỏng ⇒ 401 (token chết); gói ⇒ 403 kèm mã gói; quá trần ⇒ 429.
 */
@RequiredArgsConstructor
public class McpTokenAuthenticationFilter extends OncePerRequestFilter {

    static final String MCP_FEATURE = "MCP";
    private static final String BEARER = "Bearer ";
    /** Token thật dài 51 ký tự; header dài bất thường bị bỏ trước khi băm. */
    private static final int MAX_TOKEN_LENGTH = 128;
    private static final int LAST_USED_RESOLUTION_MINUTES = 5;

    private final McpAccessTokenRepository tokenRepository;
    private final CustomUserDetailsService userDetailsService;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final RateLimitService rateLimitService;
    private final McpProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER)) {
            chain.doFilter(request, response); // chưa xác thực ⇒ entry point trả 401 + challenge
            return;
        }
        String token = header.substring(BEARER.length()).trim();
        if (!token.startsWith(McpTokens.PREFIX) || token.length() > MAX_TOKEN_LENGTH) {
            McpErrorWriter.unauthorized(response, objectMapper, true);
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);
        Optional<McpAccessToken> found = tokenRepository.findByTokenHash(McpTokens.hash(token));
        if (found.isEmpty() || found.get().getRevokedAt() != null || !found.get().getExpiresAt().isAfter(now)) {
            McpErrorWriter.unauthorized(response, objectMapper, true);
            return;
        }
        McpAccessToken row = found.get();

        CustomUserDetails user;
        try {
            user = (CustomUserDetails) userDetailsService.loadUserById(row.getUserId());
        } catch (UsernameNotFoundException e) {
            McpErrorWriter.unauthorized(response, objectMapper, true);
            return;
        }
        // Đổi/đặt lại mật khẩu, đăng xuất mọi thiết bị, khoá user đều tăng sessionVersion ⇒ token chết theo phiên web.
        if (!user.isAccountNonLocked() || !Objects.equals(user.getSessionVersion(), row.getSessionVersion())) {
            McpErrorWriter.unauthorized(response, objectMapper, true);
            return;
        }

        try {
            profileAccessService.verifyAccess(row.getUserId(), row.getProfileId(), ProfileRole.USER);
            entitlementsService.requireFeature(row.getProfileId(), MCP_FEATURE);
        } catch (AppException e) {
            ErrorCode code = e.getErrorCode();
            if (code == ErrorCode.BILLING_LOCKED || code == ErrorCode.BILLING_FEATURE_NOT_IN_PLAN) {
                McpErrorWriter.write(response, objectMapper, HttpServletResponse.SC_FORBIDDEN, code.getCode(), e.getMessage());
            } else {
                McpErrorWriter.unauthorized(response, objectMapper, true); // mất quyền / profile trong thùng rác
            }
            return;
        }

        if (!rateLimitService.isMcpCallAllowed(row.getId(), properties.getCallsPerMinute())) {
            response.setHeader("Retry-After", "60");
            McpErrorWriter.write(response, objectMapper, 429, ErrorCode.TOO_MANY_REQUESTS.getCode(),
                    ErrorCode.TOO_MANY_REQUESTS.getMessage());
            return;
        }
        tokenRepository.touchLastUsed(row.getId(), now, now.minusMinutes(LAST_USED_RESOLUTION_MINUTES));

        user.setActiveProfileId(row.getProfileId());
        user.setImpersonatorId(null);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
        request.setAttribute(McpCaller.ATTRIBUTE, new McpCaller(row.getId(), row.getUserId(), user.getUser().getUsername(),
                row.getProfileId(), row.getScope(), row.getExpiresAt()));
        MDC.put("userId", row.getUserId());
        MDC.put("via", "mcp");
        MDC.put("mcpTokenId", row.getId());
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("via");
            MDC.remove("mcpTokenId");
            MDC.remove("userId");
        }
    }
}
