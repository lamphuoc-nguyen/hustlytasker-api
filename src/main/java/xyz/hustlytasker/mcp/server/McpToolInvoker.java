package xyz.hustlytasker.mcp.server;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bọc MỌI lượt gọi tool (D-BG7-8). Exception lọt khỏi handler của SDK thành JSON-RPC {@code -32603} mang NGUYÊN message
 * (A1-8) ⇒ ở đây bắt hết: {@link AppException} ⇒ tool error {@code [mã] thông điệp} + {@code structuredContent {code,
 * message}} để AI tự sửa; lỗi lạ ⇒ thông điệp chung, chi tiết chỉ nằm trong log.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpToolInvoker {

    private final JsonMapper jsonMapper;

    public McpSchema.CallToolResult invoke(McpTool tool, McpTransportContext transportContext, McpSchema.CallToolRequest request) {
        Object caller = transportContext.get(McpCaller.ATTRIBUTE);
        if (!(caller instanceof McpCaller mcpCaller)) {
            return error(ErrorCode.UNAUTHORIZED.getCode(), ErrorCode.UNAUTHORIZED.getMessage());
        }
        // Bất biến BG7-F2: SecurityContext phải mang ĐÚNG chủ token. Service và audit ({@code AuditLogServiceImpl} đọc
        // principal) tin SecurityContext; một filter khác chạy ngoài chain MCP mà ghi đè nó sẽ làm thao tác đứng tên người khác.
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof CustomUserDetails principal)
                || !mcpCaller.userId().equals(principal.getId())) {
            log.error("MCP principal mismatch for token {}: SecurityContext does not hold the token owner", mcpCaller.tokenId());
            return error(ErrorCode.UNAUTHORIZED.getCode(), ErrorCode.UNAUTHORIZED.getMessage());
        }
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        try {
            Object result = tool.call(new McpCallContext(mcpCaller, arguments));
            return McpSchema.CallToolResult.builder()
                    .structuredContent(result)
                    .addTextContent(jsonMapper.writeValueAsString(result))
                    .isError(false)
                    .build();
        } catch (AppException e) {
            return error(e.getErrorCode().getCode(), e.getMessage());
        } catch (RuntimeException e) {
            log.error("MCP tool {} failed for token {}", tool.name(), mcpCaller.tokenId(), e);
            return error(ErrorCode.INTERNAL_SERVER_ERROR.getCode(), "Lỗi hệ thống khi chạy tool — thử lại sau");
        }
    }

    private static McpSchema.CallToolResult error(int code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        return McpSchema.CallToolResult.builder()
                .structuredContent(body)
                .addTextContent("[" + code + "] " + message)
                .isError(true)
                .build();
    }
}
