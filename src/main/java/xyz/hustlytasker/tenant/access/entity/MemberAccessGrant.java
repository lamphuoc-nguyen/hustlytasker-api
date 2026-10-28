package xyz.hustlytasker.tenant.access.entity;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

/**
 * One access decision for one (person, key) — V88. The Owner slot (OWNER_DIRECT / MIGRATION) and the delegated slot
 * (DELEGATED) are separate rows, so revoking a delegation never touches what the Owner set directly (P07).
 */
@Entity
@Table(name = "\"MemberAccessGrant\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberAccessGrant implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"userId\"", nullable = false, columnDefinition = "text")
    private String userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "permission", nullable = false, columnDefinition = "text")
    private AccessPermission permission;

    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, columnDefinition = "text")
    private AccessMode mode;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, columnDefinition = "text")
    private GrantSource source;

    /** Set exactly when {@code source = DELEGATED}. */
    @Column(name = "\"delegationId\"", columnDefinition = "text")
    private String delegationId;

    /** Null for MIGRATION. */
    @Column(name = "\"grantedById\"", columnDefinition = "text")
    private String grantedById;

    /** The stored project list of a PROJECTS row (raw ids; each covers its sub-clients at read time). */
    @Builder.Default
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "\"MemberAccessGrantProject\"", schema = "public",
            joinColumns = @JoinColumn(name = "\"grantId\""))
    @Column(name = "\"clientId\"", nullable = false)
    private Set<Integer> clientIds = new HashSet<>();

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    public boolean isOwnerSlot() {
        return source == GrantSource.OWNER_DIRECT || source == GrantSource.MIGRATION;
    }
}
