package xyz.hustlytasker.tenant.access.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;

import java.time.LocalDateTime;

/**
 * Append-only log of access changes (V88): GRANT_SET, GRANT_RESET, SCOPE_SET, DELEGATION_SET, DELEGATION_REVOKED,
 * MIGRATION_SEED. {@code before}/{@code after} are small JSON objects with user and client ids only.
 */
@Entity
@Table(name = "\"MemberAccessChange\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberAccessChange implements WorkspaceScopedEntity {

    public static final String GRANT_SET = "GRANT_SET";
    public static final String GRANT_RESET = "GRANT_RESET";
    public static final String SCOPE_SET = "SCOPE_SET";
    public static final String DELEGATION_SET = "DELEGATION_SET";
    public static final String DELEGATION_REVOKED = "DELEGATION_REVOKED";
    public static final String MIGRATION_SEED = "MIGRATION_SEED";

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"actorUserId\"", columnDefinition = "text")
    private String actorUserId;

    @Column(name = "\"targetUserId\"", nullable = false, columnDefinition = "text")
    private String targetUserId;

    @Column(name = "kind", nullable = false, columnDefinition = "text")
    private String kind;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"before\"", columnDefinition = "jsonb")
    private String before;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "\"after\"", columnDefinition = "jsonb")
    private String after;

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
