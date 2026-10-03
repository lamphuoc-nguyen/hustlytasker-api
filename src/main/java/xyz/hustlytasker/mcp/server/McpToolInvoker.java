package xyz.hustlytasker.mcp.server;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import xyz.hustlytasker.auth.security.CustomUserDetails;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.mcp.config.McpProperties;
import xyz.hustlytasker.mcp.entity.McpTokenScope;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Bọc MỌI lượt gọi tool (D-BG7-8). Exception lọt khỏi handler của SDK thành JSON-RPC {@code -32603} mang NGUYÊN message
 * (A1-8) ⇒ ở đây bắt hết: {@link AppException} ⇒ tool error {@code [mã] thông điệp} + {@code structuredContent {code,
 * message}} để AI tự sửa; lỗi lạ ⇒ thông điệp chung, chi tiết chỉ nằm trong log.
 *
 * <p>Tool GHI ({@code !readOnly()}, BG7 E): token phải là {@code READ_WRITE} (D-BG7-10) — token READ vốn chỉ thấy tool đọc
 * trong {@code tools/list} ({@code McpServerConfig}), đây là lớp chặn thứ hai khi gọi thẳng tên — rồi trần ghi theo user
 * (D-BG7-12). Cả hai kiểm TRƯỚC khi tool chạy, nên không lượt ghi nào lọt qua dù tool quên kiểm.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class McpToolInvoker {

    private final JsonMapper jsonMapper;
    private final RateLimitService rateLimitService;
    private final McpProperties mcpProperties;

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
        if (!tool.readOnly()) {
            if (mcpCaller.scope() != McpTokenScope.READ_WRITE) {
                return error(ErrorCode.MCP_WRITE_SCOPE_REQUIRED.getCode(), ErrorCode.MCP_WRITE_SCOPE_REQUIRED.getMessage());
            }
            if (!rateLimitService.isMcpWriteAllowed(mcpCaller.userId(), mcpProperties.getWritesPerMinute())) {
                return error(ErrorCode.TOO_MANY_REQUESTS.getCode(), ErrorCode.TOO_MANY_REQUESTS.getMessage());
            }
        }
        Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
        try {
            // Spec v2 §8/§14: any status move a tool makes (update_task_status, bulk, assign, claim...) is recorded as the
            // AI's, under the token owner's user id — the services read this back when they write status history.
            Object result = withoutHiddenFields(xyz.hustlytasker.task.util.TaskStatusOrigin.call(
                    xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger.AI,
                    xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType.AI,
                    () -> tool.call(new McpCallContext(mcpCaller, arguments))));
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

    /**
     * Q-BG7-3 (chủ dự án 2026-09-27, "no frame io"): trường Frame.io không bao giờ ra qua MCP — kể cả với admin và người nhận
     * task, dù app vẫn trả cho họ ({@code TaskFieldMasker}) — vì kết quả tool vào ngữ cảnh AI và tới nhà cung cấp mô hình. Gỡ
     * theo tên khoá ở mọi độ sâu, trên CÙNG một cây dùng cho cả {@code structuredContent} lẫn bản text, nên tool sau này trả task
     * lồng trong list/map cũng được che. Không dùng mixin Jackson: {@code McpServerConfig} bọc chính {@link JsonMapper} dùng chung
     * của app, mixin sẽ gỡ luôn ở REST.
     */
    static final Set<String> HIDDEN_FIELDS = Set.of("framePassword", "frameUsername", "frameNote");

    private Object withoutHiddenFields(Object result) {
        if (result == null) {
            return null;
        }
        JsonNode tree = jsonMapper.valueToTree(result);
        strip(tree);
        return tree;
    }

    private static void strip(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.remove(HIDDEN_FIELDS);
        }
        if (node.isContainer()) {
            node.forEach(McpToolInvoker::strip);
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
