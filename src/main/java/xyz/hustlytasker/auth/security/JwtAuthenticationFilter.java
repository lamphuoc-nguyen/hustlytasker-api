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
import xyz.hustlytasker.auth.repository.SessionRepository;
import xyz.hustlytasker.auth.util.CookieUtil;
import xyz.hustlytasker.auth.util.JwtUtil;
import org.slf4j.MDC;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtUtil jwtUtil;
    private final CookieUtil cookieUtil;
    private final CustomUserDetailsService userDetailsService;
    private final SessionRepository sessionRepository;
    private final Clock clock;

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
                } else if (tokenSessionVersion == null || !tokenSessionVersion.equals(userDetails.getSessionVersion())) {
                    log.debug("Session version mismatch for user {}. Token version: {}, DB version: {}",
                            userId, tokenSessionVersion, userDetails.getSessionVersion());
                } else if (!signInIsLive(jwt, userId)) {
                    log.debug("Rejecting access token of user {}: its sign-in is logged out, revoked or expired", userId);
                } else {
                    userDetails.setActiveProfileId(jwtUtil.extractActiveProfileId(jwt));
                    userDetails.setImpersonatorId(jwtUtil.extractImpersonatorId(jwt));
                    userDetails.setSessionId(jwtUtil.extractSessionId(jwt));
                    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                            userDetails,
                            null,
                            userDetails.getAuthorities()
                    );
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                    MDC.put("userId", userId);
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

    /**
     * QA VQ-08 (ACC-07) — logout used to revoke only the refresh {@code Session}; a copied access token kept working for the
     * rest of its 15 minutes because nothing tied it to that session. The token now names its sign-in (claim {@code sid} =
     * {@code Session.familyId}) and is accepted only while that sign-in still has a live row: one indexed look-up
     * ({@code Session_familyId_live_idx}), run only after the signature, expiry, lock and {@code sessionVersion} checks passed.
     *
     * <p>A token without {@code sid} was minted before this change (owner decision 2026-10-09): accepted until its natural
     * expiry and never longer — at most one access-token lifetime after its {@code iat}, whatever {@code exp} it carries.
     * JWT times are wall-clock ({@code JwtUtil} signs with {@code new Date()}), so this one compares with {@link Instant#now()};
     * the session row is compared with the application {@link Clock}, like every other session decision.
     */
    private boolean signInIsLive(String jwt, String userId) {
        String sessionId = jwtUtil.extractSessionId(jwt);
        if (sessionId == null) {
            Date issuedAt = jwtUtil.extractIssuedAt(jwt);
            return issuedAt != null
                    && Instant.now().isBefore(issuedAt.toInstant().plusMillis(jwtUtil.getAccessTokenExpirationMs()));
        }
        boolean live = sessionRepository.existsByFamilyIdAndRevokedAtIsNullAndExpiresAtAfter(sessionId, LocalDateTime.now(clock));
        if (!live) {
            log.debug("Access token of user {} names sign-in {} which is no longer live", userId, sessionId);
        }
        return live;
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
