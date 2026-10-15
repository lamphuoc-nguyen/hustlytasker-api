package xyz.hustlytasker.tenant.access;

import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Everything one person may see or edit in one workspace, resolved at read time (SPEC.md §2.1.2). Never cached beyond the
 * request that asked: a revocation or a narrowed delegation shows on the very next call (P07, P08).
 *
 * @param role              the caller's workspace role, null when they are not a member (then every key is OFF)
 * @param permissions       one entry per {@link AccessPermission}, never missing
 * @param managedProjectIds the Supervisor's stored managed projects (raw, not expanded); empty for everyone else
 */
public record EffectiveAccess(String userId, String workspaceId, WorkspaceRole role,
                              Map<AccessPermission, EffectivePermission> permissions,
                              Set<Integer> managedProjectIds) {

    public EffectiveAccess {
        permissions = Collections.unmodifiableMap(new EnumMap<>(permissions));
        managedProjectIds = managedProjectIds == null ? Set.of() : Set.copyOf(managedProjectIds);
    }

    public ScopeSpec scope(AccessPermission permission) {
        EffectivePermission p = permissions.get(permission);
        return p == null ? ScopeSpec.off() : p.scope();
    }

    public EffectivePermission permission(AccessPermission permission) {
        EffectivePermission p = permissions.get(permission);
        return p == null ? new EffectivePermission(ScopeSpec.off(), PermissionSource.ROLE_DEFAULT) : p;
    }

    public boolean isMember() {
        return role != null;
    }

    public boolean isOwner() {
        return role == WorkspaceRole.OWNER;
    }

    /** "Can do {@code permission} on a record of {@code clientId}" — for money and the D1 edits. */
    public boolean covers(AccessPermission permission, Integer clientId) {
        return scope(permission).coversClient(clientId);
    }
}
