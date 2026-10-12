package xyz.hustlytasker.tenant.service;

import java.util.Optional;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.4) — a module that must keep a soft-deleted workspace from being hard-deleted
 * implements this port; {@code WorkspaceServiceImpl.hardDeleteExpiredWorkspaces} asks every implementation BEFORE it
 * publishes {@code WorkspaceHardDeletedEvent}, so a refused workspace loses nothing (no listener has cleaned anything yet).
 * A refused workspace stays SOFT_DELETED; the nightly cron asks again (and logs again) the next night.
 *
 * <p>Same port shape as {@code task.rank.MonthlyRankQuery}: declared by the module that asks ({@code tenant}), implemented by
 * the module that knows ({@code payroll}: a workspace with PAID payroll keeps its paid history) — no edge
 * {@code tenant -> payroll}.
 */
public interface WorkspaceHardDeleteGuard {

    /**
     * Empty = no objection. Otherwise a short reason for the log line; the workspace is kept this night. Must not throw for
     * an unknown workspace (return empty).
     */
    Optional<String> hardDeleteRefusal(String workspaceId);
}
