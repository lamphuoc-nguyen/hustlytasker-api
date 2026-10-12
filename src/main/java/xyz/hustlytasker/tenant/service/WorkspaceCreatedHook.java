package xyz.hustlytasker.tenant.service;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.2, §5 "missed tasks"; review fix ka-final) — a module that must set something up
 * for every NEW workspace implements this port. {@code ProfileServiceImpl.createWorkspace} calls each implementation inside the
 * creating transaction, right after the owner's membership: a failure rolls the new workspace back with it.
 *
 * <p>Same port shape as {@link WorkspaceHardDeleteGuard}: declared by the module that acts ({@code tenant}), implemented by the
 * module that knows ({@code payroll} opens the workspace's first payroll period, so the very first task already gets the
 * "newest open period" default instead of landing in "Tasks without a period") — no edge {@code tenant -> payroll}.
 */
public interface WorkspaceCreatedHook {

    /** A workspace was just created (same transaction). Must not depend on anything the caller has not written yet. */
    void workspaceCreated(String workspaceId, String profileId, String creatorUserId);
}
