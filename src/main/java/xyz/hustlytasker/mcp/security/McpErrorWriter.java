package xyz.hustlytasker.mcp.security;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.dto.response.ApiResponse;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.io.IOException;

/**
 * Ghi lỗi tầng HTTP của {@code /api/mcp} TRỰC TIẾP, không {@code sendError}: {@code sendError} rơi sang {@code /error}, nơi
 * chain web chặn và đổi mã thành 401/403 khác đi (A1). Thân lỗi cùng dạng {@code ApiResponse} như REST.
 */
final class McpErrorWriter {

    static final String CHALLENGE = "Bearer realm=\"hustlytasker-mcp\"";

    private McpErrorWriter() {
    }

    static void unauthorized(HttpServletResponse response, ObjectMapper objectMapper, boolean invalidToken) throws IOException {
        response.setHeader("WWW-Authenticate", invalidToken ? CHALLENGE + ", error=\"invalid_token\"" : CHALLENGE);
        write(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED, ErrorCode.UNAUTHORIZED.getCode(), ErrorCode.UNAUTHORIZED.getMessage());
    }

    static void write(HttpServletResponse response, ObjectMapper objectMapper, int status, int code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.builder().code(code).message(message).build());
    }
}
