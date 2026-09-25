package xyz.hustlytasker.mcp.server;

import xyz.hustlytasker.mcp.entity.McpTokenScope;

import java.time.LocalDateTime;

/**
 * Người gọi của một request {@code /api/mcp} — dựng bởi {@code McpTokenAuthenticationFilter} sau khi token qua đủ các
 * cổng của D-BG7-5, gắn vào request attribute {@link #ATTRIBUTE}. {@code profileId} là profile CỦA TOKEN: mọi tool
 * phải rào workspace/task về đúng profile này (D-BG7-6), vì service Java tự suy profile từ workspace.
 */
public record McpCaller(
        String tokenId,
        String userId,
        String username,
        String profileId,
        McpTokenScope scope,
        LocalDateTime expiresAt
) {
    public static final String ATTRIBUTE = McpCaller.class.getName();
}
