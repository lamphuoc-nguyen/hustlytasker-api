package xyz.hustlytasker.mcp.controller;

import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.mcp.entity.McpTokenScope;
import xyz.hustlytasker.mcp.security.McpSecurityConfig;
import xyz.hustlytasker.mcp.server.McpCaller;
import xyz.hustlytasker.mcp.server.McpServerConfig;

import java.io.IOException;

/**
 * Cửa HTTP của máy chủ MCP (Streamable HTTP, stateless). POST ⇒ chuyển nguyên request cho transport của SDK. Mọi method
 * khác ⇒ 405 + {@code Allow: POST}, TỰ ghi: client (Claude Code) gửi GET sau {@code initialize} và bỏ qua 405, nhưng một
 * 401 ở đây sẽ đẩy nó đi dò OAuth (A2).
 */
@Hidden
@RestController
public class McpEndpointController {

    private final HttpServletStatelessServerTransport readWriteTransport;
    private final HttpServletStatelessServerTransport readOnlyTransport;

    public McpEndpointController(
            @Qualifier(McpServerConfig.READ_WRITE_TRANSPORT) HttpServletStatelessServerTransport readWriteTransport,
            @Qualifier(McpServerConfig.READ_ONLY_TRANSPORT) HttpServletStatelessServerTransport readOnlyTransport) {
        this.readWriteTransport = readWriteTransport;
        this.readOnlyTransport = readOnlyTransport;
    }

    /** BG7 E (D-BG7-10): token {@code READ_WRITE} ⇒ máy chủ đủ tool; còn lại (READ, hoặc thiếu người gọi) ⇒ máy chủ chỉ đọc. */
    @PostMapping(McpSecurityConfig.ENDPOINT)
    public void post(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        boolean readWrite = request.getAttribute(McpCaller.ATTRIBUTE) instanceof McpCaller caller
                && caller.scope() == McpTokenScope.READ_WRITE;
        (readWrite ? readWriteTransport : readOnlyTransport).service(request, response);
    }

    @RequestMapping(value = McpSecurityConfig.ENDPOINT,
            method = {RequestMethod.GET, RequestMethod.DELETE, RequestMethod.PUT, RequestMethod.PATCH})
    public void methodNotAllowed(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        response.setHeader("Allow", "POST");
    }
}
