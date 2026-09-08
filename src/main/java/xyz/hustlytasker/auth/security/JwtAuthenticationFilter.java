package xyz.hustlytasker.auth.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import org.slf4j.MDC;

import java.io.IOException;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final CookieUtil cookieUtil;
    private final CustomUserDetailsService userDetailsService;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            String jwt = resolveToken(request);

            if (StringUtils.hasText(jwt) && jwtUtil.validateAccessToken(jwt)) {
                String userId = jwtUtil.extractUserId(jwt);
                Integer tokenSessionVersion = jwtUtil.extractSessionVersion(jwt);

                CustomUserDetails userDetails = (CustomUserDetails) userDetailsService.loadUserById(userId);

                // Filter này dựng Authentication bằng tay nên KHÔNG đi qua UserDetailsChecker
                // của Spring Security — isAccountNonLocked() vì thế từng là code chết, và một
                // tài khoản bị khoá vẫn dùng access token còn hạn bình thường. Kiểm ở đây để
                // khoá có hiệu lực ngay thay vì phải đợi access token hết hạn (tối đa 15 phút).
                if (!userDetails.isAccountNonLocked()) {
                    log.debug("Rejecting authentication for locked account {}", userId);
                } else if (tokenSessionVersion != null && tokenSessionVersion.equals(userDetails.getSessionVersion())) {
                    userDetails.setActiveProfileId(jwtUtil.extractActiveProfileId(jwt));
                    userDetails.setImpersonatorId(jwtUtil.extractImpersonatorId(jwt));
                    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                            userDetails,
                            null,
                            userDetails.getAuthorities()
                    );
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    MDC.put("userId", userId);
                } else {
                    log.debug("Session version mismatch for user {}. Token version: {}, DB version: {}",
                            userId, tokenSessionVersion, userDetails.getSessionVersion());
                }
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context: {}", ex.getMessage());
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.clear();
        }
    }

    private String resolveToken(HttpServletRequest request) {
        var cookieToken = cookieUtil.getCookieValue(request, CookieUtil.ACCESS_TOKEN_COOKIE);
        if (cookieToken.isPresent() && StringUtils.hasText(cookieToken.get())) {
            return cookieToken.get();
        }

        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }

        return null;
    }
}
