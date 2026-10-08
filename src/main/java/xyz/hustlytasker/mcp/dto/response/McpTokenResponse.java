package xyz.hustlytasker.mcp.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import xyz.hustlytasker.mcp.entity.McpTokenScope;

import java.time.LocalDateTime;

/**
 * Một token MCP như người dùng thấy. Không bao giờ mang plaintext hay hash.
 *
 * <p>{@code status} ∈ {@code ACTIVE}, {@code EXPIRED}, {@code REVOKED} tính tại thời điểm trả. {@code ownerUserId} /
 * {@code ownerUsername} chỉ có ở danh sách "tất cả token" của OWNER/ADMIN profile.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record McpTokenResponse(
        String id,
        String name,
        String displayHint,
        McpTokenScope scope,
        String status,
        LocalDateTime createdAt,
        LocalDateTime expiresAt,
        LocalDateTime lastUsedAt,
        LocalDateTime revokedAt,
        String ownerUserId,
        String ownerUsername
) {
}
