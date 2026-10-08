package xyz.hustlytasker.mcp.dto.response;

/** Trả đúng một lần lúc tạo: {@code token} là plaintext, server không giữ lại và không bao giờ hiện lại. */
public record CreatedMcpTokenResponse(String token, McpTokenResponse meta) {
}
