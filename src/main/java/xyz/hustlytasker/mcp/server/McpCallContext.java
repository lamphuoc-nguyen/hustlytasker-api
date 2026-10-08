package xyz.hustlytasker.mcp.server;

import java.util.Map;

/** Một lượt gọi tool: người gọi (đã xác thực) + tham số đã qua kiểm JSON Schema của SDK. */
public record McpCallContext(McpCaller caller, Map<String, Object> arguments) {
}
