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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import xyz.hustlytasker.common.entity.WorkspaceScopedEntity;
import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/**
 * Owner → Supervisor delegation (V88): which keys the Supervisor may grant again, to which editors, up to which scope. One
 * active row per Supervisor; narrowing edits it in place, revoking stamps {@code revokedAt}. Delegated grants are clamped by
 * it at read time, so a narrower delegation narrows them at once.
 */
@Entity
@Table(name = "\"MemberAccessDelegation\"", schema = "public")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberAccessDelegation implements WorkspaceScopedEntity {

    @Id
    @Column(name = "id", updatable = false, nullable = false, columnDefinition = "text")
    private String id;

    @Column(name = "\"workspaceId\"", nullable = false, columnDefinition = "text")
    private String workspaceId;

    @Column(name = "\"supervisorUserId\"", nullable = false, columnDefinition = "text")
    private String supervisorUserId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "\"allowedPermissions\"", nullable = false, columnDefinition = "text[]")
    private String[] allowedPermissions;

    /** Ceiling for every allowed key: OWN (views only), PROJECTS ({@link #clientIds}) or WORKSPACE. */
    @Enumerated(EnumType.STRING)
    @Column(name = "\"maxMode\"", nullable = false, columnDefinition = "text")
    private AccessMode maxMode;

    /** True: the editor population is every MEMBER of the workspace; false: {@link #editorUserIds}. */
    @Column(name = "\"allEditors\"", nullable = false)
    private boolean allEditors;

    @Column(name = "\"grantedById\"", nullable = false, columnDefinition = "text")
    private String grantedById;

    @Builder.Default
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "\"MemberAccessDelegationProject\"", schema = "public",
            joinColumns = @JoinColumn(name = "\"delegationId\""))
    @Column(name = "\"clientId\"", nullable = false)
    private Set<Integer> clientIds = new HashSet<>();

    @Builder.Default
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "\"MemberAccessDelegationEditor\"", schema = "public",
            joinColumns = @JoinColumn(name = "\"delegationId\""))
    @Column(name = "\"editorUserId\"", nullable = false, columnDefinition = "text")
    private Set<String> editorUserIds = new HashSet<>();

    @Column(name = "\"createdAt\"", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "\"updatedAt\"", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "\"revokedAt\"")
    private LocalDateTime revokedAt;

    public boolean isActive() {
        return revokedAt == null;
    }

    public Set<AccessPermission> permissions() {
        Set<AccessPermission> set = EnumSet.noneOf(AccessPermission.class);
        if (allowedPermissions != null) {
            Arrays.stream(allowedPermissions).map(AccessPermission::parse).flatMap(Optional::stream).forEach(set::add);
        }
        return set;
    }

    public void assignPermissions(Set<AccessPermission> permissions) {
        this.allowedPermissions = permissions.stream().sorted().map(Enum::name).toArray(String[]::new);
    }

    /** The editor population; a MEMBER role check is the resolver's job. */
    public boolean coversEditor(String userId) {
        return allEditors || editorUserIds.contains(userId);
    }
}
