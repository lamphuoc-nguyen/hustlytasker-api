package xyz.hustlytasker.tenant.access.service.impl;

import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectivePermission;
import xyz.hustlytasker.tenant.access.PermissionSource;
import xyz.hustlytasker.tenant.access.ScopeSpec;
import xyz.hustlytasker.tenant.access.entity.GrantSource;
import xyz.hustlytasker.tenant.access.entity.MemberAccessDelegation;
import xyz.hustlytasker.tenant.access.entity.MemberAccessGrant;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The pure rules of SPEC.md §2.1.2 — no repository, so {@code AccessResolverTest} covers every branch without a database.
 * {@link EffectiveAccessServiceImpl} loads the rows and calls in here; {@link MemberAccessAdminServiceImpl} uses the same
 * functions to check a Supervisor's write against their delegation and their own scope.
 */
final class AccessResolver {

    /** Stored project ids → expanded ids of the workspace's profile ({@link ClientScopeExpander#expand}). */
    interface Expander extends Function<Collection<Integer>, Set<Integer>> {
    }

    /**
     * One person as the rules need them: role, their grant rows (both slots) and their stored managed projects.
     * {@code role == null} = not a member.
     */
    record Subject(String userId, WorkspaceRole role, List<MemberAccessGrant> grants, Set<Integer> managedProjectIds) {
        Subject {
            grants = grants == null ? List.of() : grants;
            managedProjectIds = managedProjectIds == null ? Set.of() : managedProjectIds;
        }

        MemberAccessGrant ownerRow(AccessPermission key) {
            return grants.stream().filter(g -> g.getPermission() == key && g.isOwnerSlot()).findFirst().orElse(null);
        }

        MemberAccessGrant delegatedRow(AccessPermission key) {
            return grants.stream().filter(g -> g.getPermission() == key && g.getSource() == GrantSource.DELEGATED)
                    .findFirst().orElse(null);
        }
    }

    /** A delegation with the Supervisor who holds it (null supervisor = no longer a member). */
    record Delegator(MemberAccessDelegation delegation, Subject supervisor) {
    }

    private AccessResolver() {
    }

    /** Every key for {@code subject}; {@code delegators} looks a delegated row's delegation up by id (null = missing). */
    static Map<AccessPermission, EffectivePermission> resolve(Subject subject, Function<String, Delegator> delegators,
                                                             Expander expander) {
        Map<AccessPermission, EffectivePermission> result = new EnumMap<>(AccessPermission.class);
        for (AccessPermission key : AccessPermission.values()) {
            result.put(key, resolve(subject, key, delegators, expander));
        }
        return result;
    }

    static EffectivePermission resolve(Subject subject, AccessPermission key, Function<String, Delegator> delegators,
                                       Expander expander) {
        if (subject.role() == null) {
            return new EffectivePermission(ScopeSpec.off(), PermissionSource.ROLE_DEFAULT);       // rule 1
        }
        if (subject.role() == WorkspaceRole.OWNER) {
            return new EffectivePermission(ScopeSpec.workspace(), PermissionSource.ROLE_DEFAULT); // rule 2
        }
        MemberAccessGrant ownerRow = subject.ownerRow(key);
        if (ownerRow != null) {                                                                   // rule 3, explicit OFF too
            return new EffectivePermission(rowScope(ownerRow, subject.userId(), expander),
                    ownerRow.getSource() == GrantSource.MIGRATION ? PermissionSource.MIGRATION : PermissionSource.OWNER);
        }
        MemberAccessGrant delegatedRow = subject.delegatedRow(key);
        if (delegatedRow != null) {                                                               // rule 4
            ScopeSpec delegated = delegatedScope(subject, key, delegatedRow,
                    delegators.apply(delegatedRow.getDelegationId()), expander);
            if (delegated != null) {
                return new EffectivePermission(delegated, PermissionSource.DELEGATED);
            }
        }
        return new EffectivePermission(roleDefault(subject, key, expander), PermissionSource.ROLE_DEFAULT); // rule 5
    }

    /**
     * Rules 1, 2, 3 and 5 only — what a Supervisor can see by themselves, the bound of everything they delegate. Their own
     * delegated rows (possible only if they were an Editor once) never widen what they can hand out.
     */
    static ScopeSpec baseScope(Subject subject, AccessPermission key, Expander expander) {
        if (subject == null || subject.role() == null) {
            return ScopeSpec.off();
        }
        if (subject.role() == WorkspaceRole.OWNER) {
            return ScopeSpec.workspace();
        }
        MemberAccessGrant ownerRow = subject.ownerRow(key);
        if (ownerRow != null) {
            return rowScope(ownerRow, subject.userId(), expander);
        }
        return roleDefault(subject, key, expander);
    }

    /**
     * The delegation's ceiling for one key: OFF when the key is not delegated (or OWN is the ceiling of a money/edit key);
     * OWN, PROJECTS(the delegation's projects) or WORKSPACE otherwise.
     */
    static ScopeSpec ceiling(MemberAccessDelegation delegation, AccessPermission key, Expander expander) {
        if (delegation == null || !delegation.isActive() || !delegation.permissions().contains(key)) {
            return ScopeSpec.off();
        }
        return switch (delegation.getMaxMode()) {
            case WORKSPACE -> ScopeSpec.workspace();
            case PROJECTS -> ScopeSpec.projects(expander.apply(delegation.getClientIds()));
            case OWN -> key.allowsOwn() ? ScopeSpec.own(null, null) : ScopeSpec.off();
            case OFF -> ScopeSpec.off();
        };
    }

    /**
     * A delegated row's scope, or null when the row does not apply and the role default takes over: delegation revoked or
     * missing, its Supervisor no longer ADMIN/OWNER, the person no longer an Editor of its population, the key no longer
     * delegated — or the clamp left nothing of a non-OFF row (the row narrowed to nothing never takes away the role
     * default). A delegated OFF is the Supervisor's explicit choice and stays OFF.
     */
    static ScopeSpec delegatedScope(Subject subject, AccessPermission key, MemberAccessGrant row, Delegator delegator,
                                    Expander expander) {
        if (!delegationApplies(subject, key, delegator)) {
            return null;
        }
        if (row.getMode() == AccessMode.OFF) {
            return ScopeSpec.off();
        }
        ScopeSpec clamped = rowScope(row, subject.userId(), expander)
                .intersect(ceiling(delegator.delegation(), key, expander))
                .intersect(baseScope(delegator.supervisor(), key, expander))
                .forViewer(subject.userId());
        return clamped.isOff() ? null : clamped;
    }

    static boolean delegationApplies(Subject subject, AccessPermission key, Delegator delegator) {
        if (delegator == null || delegator.delegation() == null || !delegator.delegation().isActive()) {
            return false;
        }
        Subject supervisor = delegator.supervisor();
        if (supervisor == null || supervisor.role() == null || supervisor.role() == WorkspaceRole.MEMBER) {
            return false;
        }
        return subject.role() == WorkspaceRole.MEMBER
                && delegator.delegation().coversEditor(subject.userId())
                && delegator.delegation().permissions().contains(key);
    }

    /** A stored row as a scope for {@code viewer}. OWN rows store no project list (the write side refuses one). */
    static ScopeSpec rowScope(MemberAccessGrant row, String viewer, Expander expander) {
        return switch (row.getMode()) {
            case OFF -> ScopeSpec.off();
            case OWN -> row.getPermission().allowsOwn() ? ScopeSpec.own(viewer, null) : ScopeSpec.off();
            case PROJECTS -> ScopeSpec.projects(expander.apply(row.getClientIds()));
            case WORKSPACE -> ScopeSpec.workspace();
        };
    }

    /**
     * Rule 5. Supervisor views: their managed projects, else their own tasks (a missing scope never means all projects).
     * Editor views: own tasks. Money and edits: OFF for both. A Supervisor whose managed projects were all deleted falls back
     * to own tasks the same way.
     */
    static ScopeSpec roleDefault(Subject subject, AccessPermission key, Expander expander) {
        if (subject.role() == null) {
            return ScopeSpec.off();
        }
        if (subject.role() == WorkspaceRole.OWNER) {
            return ScopeSpec.workspace();
        }
        if (!key.allowsOwn()) {
            return ScopeSpec.off();
        }
        if (subject.role() == WorkspaceRole.ADMIN) {
            Set<Integer> managed = expander.apply(subject.managedProjectIds());
            if (!managed.isEmpty()) {
                return ScopeSpec.projects(managed);
            }
        }
        return ScopeSpec.own(subject.userId(), null);
    }
}
