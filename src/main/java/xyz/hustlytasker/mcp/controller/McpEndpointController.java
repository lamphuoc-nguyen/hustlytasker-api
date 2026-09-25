package xyz.hustlytasker.mcp.controller;

import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import xyz.hustlytasker.mcp.security.McpSecurityConfig;

import java.io.IOException;

/**
 * Cửa HTTP của máy chủ MCP (Streamable HTTP, stateless). POST ⇒ chuyển nguyên request cho transport của SDK. Mọi method
 * khác ⇒ 405 + {@code Allow: POST}, TỰ ghi: client (Claude Code) gửi GET sau {@code initialize} và bỏ qua 405, nhưng một
 * 401 ở đây sẽ đẩy nó đi dò OAuth (A2).
 */
@Hidden
@RestController
@RequiredArgsConstructor
public class McpEndpointController {

    private final HttpServletStatelessServerTransport transport;

    @PostMapping(McpSecurityConfig.ENDPOINT)
    public void post(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        transport.service(request, response);
    }

    @RequestMapping(value = McpSecurityConfig.ENDPOINT,
            method = {RequestMethod.GET, RequestMethod.DELETE, RequestMethod.PUT, RequestMethod.PATCH})
    public void methodNotAllowed(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        response.setHeader("Allow", "POST");
    }
}
