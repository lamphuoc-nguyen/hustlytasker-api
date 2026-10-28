package xyz.hustlytasker.tenant.access;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * A set of tasks one permission reaches (SPEC.md §2.1.2 "intersection algebra").
 *
 * <ul>
 *   <li>{@code OFF} — nothing.</li>
 *   <li>{@code WORKSPACE} — every task of the workspace.</li>
 *   <li>{@code PROJECTS(L)} — tasks of the clients in {@code clientIds} (already expanded through sub-clients).</li>
 *   <li>{@code OWN} — tasks assigned to the viewer ({@code ownUserId}); with {@code clientIds} it is "own tasks within L",
 *       without it every own task.</li>
 * </ul>
 *
 * <p>OWN is <b>viewer-relative</b>: when a delegated row is clamped by the Supervisor's own scope, "the Supervisor may see their
 * own tasks only" bounds the editor to the editor's own tasks — a level, not the Supervisor's task set. {@code ownUserId} is
 * filled in for the person the scope was resolved for, so R2's query predicate can use it directly.
 *
 * <p>{@code clientIds} is always expanded and closed under expansion (a root brand brings its ACTIVE sub-clients), so the
 * intersection of two expanded lists is itself expanded and nothing has to be re-expanded later.
 */
public record ScopeSpec(AccessMode mode, String ownUserId, Set<Integer> clientIds) {

    private static final ScopeSpec OFF = new ScopeSpec(AccessMode.OFF, null, null);
    private static final ScopeSpec WORKSPACE = new ScopeSpec(AccessMode.WORKSPACE, null, null);

    public ScopeSpec {
        clientIds = clientIds == null ? null : Collections.unmodifiableSet(new TreeSet<>(clientIds));
    }

    public static ScopeSpec off() {
        return OFF;
    }

    public static ScopeSpec workspace() {
        return WORKSPACE;
    }

    /** PROJECTS over an expanded list; an empty list is OFF ("a missing scope never means all projects"). */
    public static ScopeSpec projects(Collection<Integer> expandedClientIds) {
        if (expandedClientIds == null || expandedClientIds.isEmpty()) {
            return OFF;
        }
        return new ScopeSpec(AccessMode.PROJECTS, null, new LinkedHashSet<>(expandedClientIds));
    }

    /** OWN; {@code expandedClientIds == null} = every own task, an empty list = OFF. */
    public static ScopeSpec own(String ownUserId, Collection<Integer> expandedClientIds) {
        if (expandedClientIds != null && expandedClientIds.isEmpty()) {
            return OFF;
        }
        return new ScopeSpec(AccessMode.OWN, ownUserId, expandedClientIds == null ? null : new LinkedHashSet<>(expandedClientIds));
    }

    public boolean isOff() {
        return mode == AccessMode.OFF;
    }

    /** Same scope resolved for another viewer (OWN only changes; the others are viewer-independent). */
    public ScopeSpec forViewer(String userId) {
        return mode == AccessMode.OWN ? new ScopeSpec(AccessMode.OWN, userId, clientIds) : this;
    }

    /**
     * {@code this ∩ other}. OFF absorbs, WORKSPACE is neutral, PROJECTS(A) ∩ PROJECTS(B) = PROJECTS(A∩B), OWN ∩ anything keeps
     * OWN within the narrower list; an empty list is OFF. The viewer of an OWN result is this side's (else the other's).
     */
    public ScopeSpec intersect(ScopeSpec other) {
        if (isOff() || other == null || other.isOff()) {
            return OFF;
        }
        if (mode == AccessMode.WORKSPACE) {
            return other;
        }
        if (other.mode == AccessMode.WORKSPACE) {
            return this;
        }
        Set<Integer> clients = intersectBounds(clientIds, other.clientIds);
        if (mode == AccessMode.OWN || other.mode == AccessMode.OWN) {
            return own(ownUserId != null ? ownUserId : other.ownUserId, clients);
        }
        return projects(clients);
    }

    /** {@code this ⊆ other}, with OWN read as a level (viewer-relative, see class javadoc). */
    public boolean isWithin(ScopeSpec other) {
        if (isOff()) {
            return true;
        }
        if (other == null || other.isOff()) {
            return false;
        }
        if (other.mode == AccessMode.WORKSPACE) {
            return true;
        }
        if (mode == AccessMode.WORKSPACE) {
            return false;
        }
        if (mode == AccessMode.PROJECTS && other.mode == AccessMode.OWN) {
            return false; // other people's tasks in a project are not "own"
        }
        if (other.clientIds == null) {
            return true;
        }
        return clientIds != null && other.clientIds.containsAll(clientIds);
    }

    /**
     * Whether a record of {@code clientId} falls inside this scope's project bound (money, edits). OWN only bounds the
     * project here; the assignee half of OWN is the caller's to check.
     */
    public boolean coversClient(Integer clientId) {
        return switch (mode) {
            case OFF -> false;
            case WORKSPACE -> true;
            case PROJECTS, OWN -> clientIds == null || (clientId != null && clientIds.contains(clientId));
        };
    }

    private static Set<Integer> intersectBounds(Set<Integer> a, Set<Integer> b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        Set<Integer> result = new LinkedHashSet<>(a);
        result.retainAll(b);
        return result;
    }
}
