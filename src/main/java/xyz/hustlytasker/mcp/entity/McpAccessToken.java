package xyz.hustlytasker.mcp.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Token cá nhân cho máy chủ MCP ({@code V52__mcp_access_token.sql}). Chỉ lưu hash; plaintext trả đúng một lần lúc tạo.
 *
 * <p>Còn hiệu lực = {@code revokedAt IS NULL} và {@code expiresAt > now}. Ngoài ra lúc dùng (Giai đoạn C) còn phải khớp
 * {@code User.sessionVersion}, user không bị khoá, còn {@code ProfileAccess} — những điều kiện đó kiểm ở filter, không
 * suy từ hàng này.
 */
@Entity
@Table(name = "\"McpAccessToken\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class McpAccessToken {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"userId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String userId;

    @Column(name = "\"profileId\"", nullable = false, updatable = false, columnDefinition = "text")
    private String profileId;

    @Column(name = "name", nullable = false, length = 64)
    private String name;

    @Column(name = "\"tokenHash\"", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "\"displayHint\"", nullable = false, updatable = false, length = 24)
    private String displayHint;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope", nullable = false, updatable = false, length = 16)
    private McpTokenScope scope;

    @Column(name = "\"sessionVersion\"", nullable = false, updatable = false)
    private Integer sessionVersion;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"expiresAt\"", nullable = false, updatable = false)
    private LocalDateTime expiresAt;

    @Column(name = "\"lastUsedAt\"")
    private LocalDateTime lastUsedAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    @Column(name = "\"revokedByUserId\"", columnDefinition = "text")
    private String revokedByUserId;
}
