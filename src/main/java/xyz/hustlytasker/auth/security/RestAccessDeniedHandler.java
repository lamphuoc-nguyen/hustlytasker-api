package xyz.hustlytasker.auth.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.io.IOException;

/**
 * F01-7 — the sibling of RestAuthenticationEntryPoint. This one fires when the caller IS
 * authenticated but lacks the required role/authority (e.g. a non-ADMIN hitting an actuator
 * endpoint gated by hasRole("ADMIN")). Kept as a separate bean from the entry point on purpose:
 * 401 ("who are you") and 403 ("I know who you are, you can't do this") are different situations
 * for the client to react to, and Spring Security already models them as two distinct hooks.
 */
@Component
@RequiredArgsConstructor
public class RestAccessDeniedHandler implements AccessDeniedHandler {

    // tools.jackson.databind.ObjectMapper (Jackson 3) — xem giải thích đầy đủ ở
    // RestAuthenticationEntryPoint, class song sinh của handler này.
    private final ObjectMapper objectMapper;

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                        AccessDeniedException accessDeniedException) throws IOException {
        ErrorCode errorCode = ErrorCode.FORBIDDEN;
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.builder()
                .code(errorCode.getCode())
                .message(errorCode.getMessage())
                .build());
    }
}
