package xyz.hustlytasker.mcp.server;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import xyz.hustlytasker.mcp.security.McpSecurityConfig;

import java.util.List;
import java.util.Map;

/**
 * Máy chủ MCP stateless dựng thẳng trên MCP Java SDK 2.0.1 (A1, D-BG7-2).
 *
 * <p>Transport không đăng ký thành servlet riêng: {@code McpEndpointController} chuyển POST vào nó, để request đi qua
 * DispatcherServlet như mọi API (MockMvc test được, cùng xử lý lỗi). {@code immediateExecution(true)} là BẮT BUỘC: thiếu nó
 * handler chạy trên thread {@code boundedElastic} ⇒ mất SecurityContext, {@code RequestContextHolder} (cache entitlements
 * theo request) và MDC (A1-4). {@code DefaultServerTransportSecurityValidator} không khai origin ⇒ mọi request có
 * header {@code Origin} bị 403 (chống DNS rebinding — trình duyệt không có lý do gọi tới đây).
 */
@Configuration
public class McpServerConfig {

    static final String SERVER_NAME = "hustlytasker";
    static final String SERVER_VERSION = "1.0";

    @Bean
    public HttpServletStatelessServerTransport mcpTransport(JsonMapper jsonMapper) {
        return HttpServletStatelessServerTransport.builder()
                .jsonMapper(new JacksonMcpJsonMapper(jsonMapper))
                .messageEndpoint(McpSecurityConfig.ENDPOINT)
                .securityValidator(DefaultServerTransportSecurityValidator.builder().build())
                .contextExtractor(request -> {
                    Object caller = request.getAttribute(McpCaller.ATTRIBUTE);
                    return caller == null ? McpTransportContext.EMPTY
                            : McpTransportContext.create(Map.of(McpCaller.ATTRIBUTE, caller));
                })
                .build();
    }

    @Bean
    public McpStatelessSyncServer mcpServer(HttpServletStatelessServerTransport transport, JsonMapper jsonMapper,
                                            List<McpTool> tools, McpToolInvoker invoker) {
        List<McpStatelessServerFeatures.SyncToolSpecification> specs = tools.stream()
                .map(tool -> McpStatelessServerFeatures.SyncToolSpecification.builder()
                        .tool(McpSchema.Tool.builder()
                                .name(tool.name())
                                .description(tool.description())
                                .inputSchema(tool.inputSchema())
                                .annotations(McpSchema.ToolAnnotations.builder()
                                        .readOnlyHint(tool.readOnly())
                                        .destructiveHint(tool.readOnly() ? null : tool.destructive())
                                        .openWorldHint(false)
                                        .build())
                                .build())
                        .callHandler((context, request) -> invoker.invoke(tool, context, request))
                        .build())
                .toList();
        return McpServer.sync(transport)
                .serverInfo(SERVER_NAME, SERVER_VERSION)
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .jsonMapper(new JacksonMcpJsonMapper(jsonMapper))
                .immediateExecution(true)
                .validateToolInputs(true)
                .tools(specs)
                .build();
    }
}
