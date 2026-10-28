package xyz.hustlytasker.tenant.access;

/**
 * The read side of member access (SPEC.md §2.1.2), for every module that enforces it (R2 views, money, R3 edits).
 *
 * <p>Order of rules, per key: not a member → OFF; OWNER → WORKSPACE; an Owner-slot row (OWNER_DIRECT or MIGRATION, an
 * explicit OFF included) → that row; a delegated row whose delegation is active → that row ∩ the delegation's ceiling ∩ the
 * delegating Supervisor's own current scope; otherwise the role default (Supervisor: managed projects, else own tasks; money
 * and edits OFF. Editor: own tasks; money and edits OFF).
 */
public interface EffectiveAccessService {

    /** Never throws for a non-member: every key is OFF and {@code role} is null. */
    EffectiveAccess effective(String userId, String workspaceId);
}
