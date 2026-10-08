package xyz.hustlytasker.mcp.server;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.DefaultServerTransportSecurityValidator;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.beans.factory.annotation.Qualifier;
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

    /** Máy chủ cho token {@code READ_WRITE}: mọi tool. */
    public static final String READ_WRITE_TRANSPORT = "mcpTransport";
    /**
     * BG7 E (D-BG7-10): máy chủ cho token {@code READ} — chỉ đăng ký tool {@code readOnly()}, nên {@code tools/list} không bày tool ghi
     * cho AI và gọi thẳng tên tool ghi ra "unknown tool". Hai máy chủ dùng chung bộ tool + invoker; controller chọn theo phạm vi token.
     */
    public static final String READ_ONLY_TRANSPORT = "mcpReadOnlyTransport";

    @Bean(READ_WRITE_TRANSPORT)
    public HttpServletStatelessServerTransport mcpTransport(JsonMapper jsonMapper) {
        return transport(jsonMapper);
    }

    @Bean(READ_ONLY_TRANSPORT)
    public HttpServletStatelessServerTransport mcpReadOnlyTransport(JsonMapper jsonMapper) {
        return transport(jsonMapper);
    }

    @Bean
    public McpStatelessSyncServer mcpServer(@Qualifier(READ_WRITE_TRANSPORT) HttpServletStatelessServerTransport transport,
                                            JsonMapper jsonMapper, List<McpTool> tools, McpToolInvoker invoker) {
        return server(transport, jsonMapper, tools, invoker);
    }

    @Bean
    public McpStatelessSyncServer mcpReadOnlyServer(@Qualifier(READ_ONLY_TRANSPORT) HttpServletStatelessServerTransport transport,
                                                    JsonMapper jsonMapper, List<McpTool> tools, McpToolInvoker invoker) {
        return server(transport, jsonMapper, tools.stream().filter(McpTool::readOnly).toList(), invoker);
    }

    private static HttpServletStatelessServerTransport transport(JsonMapper jsonMapper) {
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

    private static McpStatelessSyncServer server(HttpServletStatelessServerTransport transport, JsonMapper jsonMapper,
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
