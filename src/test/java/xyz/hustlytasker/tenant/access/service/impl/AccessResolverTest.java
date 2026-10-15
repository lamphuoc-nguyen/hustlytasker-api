package xyz.hustlytasker.tenant.access.service.impl;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectivePermission;
import xyz.hustlytasker.tenant.access.PermissionSource;
import xyz.hustlytasker.tenant.access.ScopeSpec;
import xyz.hustlytasker.tenant.access.entity.GrantSource;
import xyz.hustlytasker.tenant.access.entity.MemberAccessDelegation;
import xyz.hustlytasker.tenant.access.entity.MemberAccessGrant;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static xyz.hustlytasker.tenant.access.AccessPermission.EDIT_BRIEF;
import static xyz.hustlytasker.tenant.access.AccessPermission.VIEW_ANALYTICS;
import static xyz.hustlytasker.tenant.access.AccessPermission.VIEW_CALENDAR;
import static xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY;
import static xyz.hustlytasker.tenant.access.AccessPermission.VIEW_WORKLOAD;

/**
 * The effective-permission rules of SPEC.md §2.1.2 without a database: role defaults, the Owner slot (explicit OFF included)
 * beating everything, delegated rows clamped by the delegation and by the delegating Supervisor's own scope at read time,
 * and a delegated row that no longer applies falling back to the role default.
 */
class AccessResolverTest {

    /** Brand 10 has projects 11 and 12; brand 20 has none. */
    private static final Map<Integer, Set<Integer>> TREE = Map.of(10, Set.of(10, 11, 12), 11, Set.of(11), 12, Set.of(12), 20, Set.of(20));

    private static final AccessResolver.Expander EXPANDER = ids -> {
        Set<Integer> out = new LinkedHashSet<>();
        ids.forEach(id -> out.addAll(TREE.getOrDefault(id, Set.of())));
        return out;
    };

    private final Map<String, AccessResolver.Delegator> delegators = new HashMap<>();
    private final Function<String, AccessResolver.Delegator> lookup = delegators::get;

    private static MemberAccessGrant row(AccessPermission key, AccessMode mode, GrantSource source, String delegationId,
                                        Integer... clientIds) {
        return MemberAccessGrant.builder().id("g-" + key + source).workspaceId("ws").userId("x").permission(key).mode(mode)
                .source(source).delegationId(delegationId).clientIds(new HashSet<>(List.of(clientIds)))
                .createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
    }

    private static AccessResolver.Subject subject(String id, WorkspaceRole role, List<MemberAccessGrant> grants, Integer... managed) {
        return new AccessResolver.Subject(id, role, new ArrayList<>(grants), new HashSet<>(List.of(managed)));
    }

    private static MemberAccessDelegation delegation(String id, AccessMode maxMode, Set<AccessPermission> keys,
                                                     Set<Integer> clients, Set<String> editors, boolean allEditors) {
        MemberAccessDelegation d = MemberAccessDelegation.builder().id(id).workspaceId("ws").supervisorUserId("sup")
                .maxMode(maxMode).allEditors(allEditors).grantedById("owner").clientIds(new HashSet<>(clients))
                .editorUserIds(new HashSet<>(editors)).createdAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build();
        d.assignPermissions(keys);
        return d;
    }

    private EffectivePermission resolve(AccessResolver.Subject s, AccessPermission key) {
        return AccessResolver.resolve(s, key, lookup, EXPANDER);
    }

    @Test
    void notAMemberIsOffEverywhereAndTheOwnerIsWorkspaceEverywhereWhateverTheRows() {
        AccessResolver.Subject stranger = subject("s", null, List.of());
        AccessResolver.Subject owner = subject("o", WorkspaceRole.OWNER, List.of(row(VIEW_MONEY, AccessMode.OFF, GrantSource.OWNER_DIRECT, null)));
        for (AccessPermission key : AccessPermission.values()) {
            assertEquals(ScopeSpec.off(), resolve(stranger, key).scope());
            assertEquals(ScopeSpec.workspace(), resolve(owner, key).scope());
            assertEquals(PermissionSource.ROLE_DEFAULT, resolve(owner, key).source());
        }
    }

    @Test
    void roleDefaults() {
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of());
        AccessResolver.Subject newSupervisor = subject("s", WorkspaceRole.ADMIN, List.of());
        AccessResolver.Subject managing = subject("m", WorkspaceRole.ADMIN, List.of(), 10);
        AccessResolver.Subject managingDeleted = subject("d", WorkspaceRole.ADMIN, List.of(), 99); // client gone

        for (AccessPermission view : List.of(VIEW_WORKLOAD, VIEW_CALENDAR, VIEW_ANALYTICS)) {
            assertEquals(ScopeSpec.own("e", null), resolve(editor, view).scope());
            assertEquals(ScopeSpec.own("s", null), resolve(newSupervisor, view).scope());
            assertEquals(ScopeSpec.projects(Set.of(10, 11, 12)), resolve(managing, view).scope());
            assertEquals(ScopeSpec.own("d", null), resolve(managingDeleted, view).scope());
        }
        for (AccessPermission key : List.of(VIEW_MONEY, EDIT_BRIEF, AccessPermission.EDIT_LINKS, AccessPermission.EDIT_CONTACTS)) {
            assertEquals(ScopeSpec.off(), resolve(editor, key).scope());
            assertEquals(ScopeSpec.off(), resolve(managing, key).scope());
            assertEquals(PermissionSource.ROLE_DEFAULT, resolve(managing, key).source());
        }
    }

    @Test
    void theOwnerSlotWinsIncludingAnExplicitOffAndMigrationIsLabelled() {
        AccessResolver.Subject supervisor = subject("s", WorkspaceRole.ADMIN, List.of(
                row(VIEW_CALENDAR, AccessMode.OFF, GrantSource.OWNER_DIRECT, null),
                row(VIEW_WORKLOAD, AccessMode.WORKSPACE, GrantSource.MIGRATION, null),
                row(VIEW_MONEY, AccessMode.PROJECTS, GrantSource.OWNER_DIRECT, null, 20)), 10);

        assertEquals(ScopeSpec.off(), resolve(supervisor, VIEW_CALENDAR).scope());
        assertEquals(PermissionSource.OWNER, resolve(supervisor, VIEW_CALENDAR).source());
        assertEquals(ScopeSpec.workspace(), resolve(supervisor, VIEW_WORKLOAD).scope());
        assertEquals(PermissionSource.MIGRATION, resolve(supervisor, VIEW_WORKLOAD).source());
        assertEquals(ScopeSpec.projects(Set.of(20)), resolve(supervisor, VIEW_MONEY).scope());
        // Untouched key: the role default.
        assertEquals(ScopeSpec.projects(Set.of(10, 11, 12)), resolve(supervisor, VIEW_ANALYTICS).scope());
    }

    @Test
    void anOwnerRowBeatsADelegatedRowOnTheSameKey() {
        MemberAccessDelegation d = delegation("d1", AccessMode.WORKSPACE, EnumSet.of(VIEW_WORKLOAD), Set.of(), Set.of(), true);
        delegators.put("d1", new AccessResolver.Delegator(d, subject("sup", WorkspaceRole.ADMIN, List.of(), 10)));
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of(
                row(VIEW_WORKLOAD, AccessMode.OFF, GrantSource.OWNER_DIRECT, null),
                row(VIEW_WORKLOAD, AccessMode.PROJECTS, GrantSource.DELEGATED, "d1", 10)));
        assertEquals(ScopeSpec.off(), resolve(editor, VIEW_WORKLOAD).scope());
        assertEquals(PermissionSource.OWNER, resolve(editor, VIEW_WORKLOAD).source());
    }

    @Test
    void aDelegatedRowIsClampedByTheCeilingAndBySupervisorsOwnScopeAtReadTime() {
        MemberAccessDelegation d = delegation("d1", AccessMode.PROJECTS, EnumSet.of(VIEW_WORKLOAD, VIEW_ANALYTICS),
                Set.of(10), Set.of("e"), false);
        AccessResolver.Subject supervisor = subject("sup", WorkspaceRole.ADMIN, List.of(), 10);
        delegators.put("d1", new AccessResolver.Delegator(d, supervisor));
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of(
                row(VIEW_WORKLOAD, AccessMode.PROJECTS, GrantSource.DELEGATED, "d1", 10, 20)));

        EffectivePermission p = resolve(editor, VIEW_WORKLOAD);
        assertEquals(ScopeSpec.projects(Set.of(10, 11, 12)), p.scope()); // 20 is cut by both limits
        assertEquals(PermissionSource.DELEGATED, p.source());

        // The Owner narrows the ceiling to project 11.
        d.getClientIds().clear();
        d.getClientIds().add(11);
        assertEquals(ScopeSpec.projects(Set.of(11)), resolve(editor, VIEW_WORKLOAD).scope());

        // The Supervisor's own scope moves to brand 20: nothing of brand 10 left to pass on ⇒ the role default.
        delegators.put("d1", new AccessResolver.Delegator(d, subject("sup", WorkspaceRole.ADMIN, List.of(), 20)));
        assertEquals(ScopeSpec.own("e", null), resolve(editor, VIEW_WORKLOAD).scope());
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
    }

    @Test
    void anOwnSupervisorBoundsDelegatedViewsToTheEditorsOwnTasks() {
        MemberAccessDelegation d = delegation("d1", AccessMode.WORKSPACE, EnumSet.of(VIEW_CALENDAR), Set.of(), Set.of(), true);
        delegators.put("d1", new AccessResolver.Delegator(d, subject("sup", WorkspaceRole.ADMIN, List.of()))); // own tasks only
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of(
                row(VIEW_CALENDAR, AccessMode.WORKSPACE, GrantSource.DELEGATED, "d1")));
        EffectivePermission p = resolve(editor, VIEW_CALENDAR);
        assertEquals(ScopeSpec.own("e", null), p.scope()); // the editor's own tasks, never the Supervisor's
        assertEquals(PermissionSource.DELEGATED, p.source());
    }

    @Test
    void aDelegatedRowStopsApplyingWhenTheDelegationNoLongerCoversIt() {
        AccessResolver.Subject supervisor = subject("sup", WorkspaceRole.ADMIN, List.of(row(VIEW_WORKLOAD, AccessMode.WORKSPACE,
                GrantSource.OWNER_DIRECT, null)));
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of(
                row(VIEW_WORKLOAD, AccessMode.WORKSPACE, GrantSource.DELEGATED, "d1")));
        MemberAccessDelegation d = delegation("d1", AccessMode.WORKSPACE, EnumSet.of(VIEW_WORKLOAD), Set.of(), Set.of("e"), false);
        delegators.put("d1", new AccessResolver.Delegator(d, supervisor));
        assertEquals(ScopeSpec.workspace(), resolve(editor, VIEW_WORKLOAD).scope());

        // key removed
        d.assignPermissions(EnumSet.of(VIEW_ANALYTICS));
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
        d.assignPermissions(EnumSet.of(VIEW_WORKLOAD));
        // editor out of the population
        d.getEditorUserIds().clear();
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
        d.getEditorUserIds().add("e");
        // revoked
        d.setRevokedAt(LocalDateTime.now());
        assertEquals(ScopeSpec.own("e", null), resolve(editor, VIEW_WORKLOAD).scope());
        d.setRevokedAt(null);
        // Supervisor demoted to Editor / gone
        delegators.put("d1", new AccessResolver.Delegator(d, subject("sup", WorkspaceRole.MEMBER, List.of())));
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
        delegators.put("d1", new AccessResolver.Delegator(d, null));
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
        // missing delegation
        delegators.clear();
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(editor, VIEW_WORKLOAD).source());
        // the person is no longer an Editor
        delegators.put("d1", new AccessResolver.Delegator(d, supervisor));
        AccessResolver.Subject promoted = subject("e", WorkspaceRole.ADMIN, editor.grants());
        assertEquals(PermissionSource.ROLE_DEFAULT, resolve(promoted, VIEW_WORKLOAD).source());
    }

    @Test
    void aDelegatedOffIsTheSupervisorsExplicitChoice() {
        MemberAccessDelegation d = delegation("d1", AccessMode.OWN, EnumSet.of(VIEW_CALENDAR), Set.of(), Set.of(), true);
        delegators.put("d1", new AccessResolver.Delegator(d, subject("sup", WorkspaceRole.ADMIN, List.of())));
        AccessResolver.Subject editor = subject("e", WorkspaceRole.MEMBER, List.of(
                row(VIEW_CALENDAR, AccessMode.OFF, GrantSource.DELEGATED, "d1")));
        assertEquals(ScopeSpec.off(), resolve(editor, VIEW_CALENDAR).scope());
        assertEquals(PermissionSource.DELEGATED, resolve(editor, VIEW_CALENDAR).source());
    }

    @Test
    void theCeilingPerKey() {
        MemberAccessDelegation own = delegation("d", AccessMode.OWN, EnumSet.of(VIEW_WORKLOAD, VIEW_MONEY), Set.of(), Set.of(), true);
        assertEquals(ScopeSpec.own(null, null), AccessResolver.ceiling(own, VIEW_WORKLOAD, EXPANDER));
        assertEquals(ScopeSpec.off(), AccessResolver.ceiling(own, VIEW_MONEY, EXPANDER)); // OWN means nothing for money
        assertEquals(ScopeSpec.off(), AccessResolver.ceiling(own, VIEW_ANALYTICS, EXPANDER)); // not delegated
        MemberAccessDelegation projects = delegation("d", AccessMode.PROJECTS, EnumSet.of(EDIT_BRIEF), Set.of(10), Set.of(), true);
        assertEquals(ScopeSpec.projects(Set.of(10, 11, 12)), AccessResolver.ceiling(projects, EDIT_BRIEF, EXPANDER));
        projects.setRevokedAt(LocalDateTime.now());
        assertEquals(ScopeSpec.off(), AccessResolver.ceiling(projects, EDIT_BRIEF, EXPANDER));
    }

    @Test
    void theSupervisorsBaseIgnoresTheirOwnDelegatedRows() {
        MemberAccessDelegation d = delegation("d9", AccessMode.WORKSPACE, EnumSet.of(VIEW_WORKLOAD), Set.of(), Set.of(), true);
        delegators.put("d9", new AccessResolver.Delegator(d, subject("boss", WorkspaceRole.ADMIN, List.of(
                row(VIEW_WORKLOAD, AccessMode.WORKSPACE, GrantSource.OWNER_DIRECT, null)))));
        AccessResolver.Subject supervisor = subject("sup", WorkspaceRole.ADMIN, List.of(
                row(VIEW_WORKLOAD, AccessMode.WORKSPACE, GrantSource.DELEGATED, "d9")));
        assertEquals(ScopeSpec.own("sup", null), AccessResolver.baseScope(supervisor, VIEW_WORKLOAD, EXPANDER));
        assertTrue(AccessResolver.baseScope(null, VIEW_WORKLOAD, EXPANDER).isOff());
        assertFalse(AccessResolver.delegationApplies(supervisor, VIEW_WORKLOAD, delegators.get("d9"))); // not an Editor
    }
}
