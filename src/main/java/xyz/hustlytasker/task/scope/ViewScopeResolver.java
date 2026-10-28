package xyz.hustlytasker.task.scope;

/**
 * The central scope resolver (SPEC.md §3.2, round R2). Every Workload / Calendar / Analytics read — HTTP and MCP alike —
 * resolves its scope here and filters in SQL; every task payload masks its money with {@link #money}. Nothing is cached
 * beyond the call: a revocation applies on the very next request (P08).
 */
public interface ViewScopeResolver {

    /**
     * The caller's scope for {@code view} at {@code location}.
     *
     * <ol>
     *   <li>Workspace MEMBER (1103 otherwise, plan lock included).</li>
     *   <li>The view's effective scope; OFF ⇒ 1615 {@code VIEW_NOT_PERMITTED}.</li>
     *   <li>A subfolder must be of this workspace (else 1615) and sets the project; a project must be of the workspace's
     *       agency (else 1615).</li>
     *   <li>Project bound = grant ∩ location; a location outside a project grant ⇒ 1615 (the same as OFF: no data, no
     *       probe). OWN keeps the caller as the only assignee; the location narrows it and an empty result is an empty
     *       list.</li>
     * </ol>
     */
    ResolvedViewScope resolve(String callerUserId, String workspaceId, ViewKey view, ViewLocation location);

    /** The caller's money visibility in the workspace (never throws; a non-member sees no money). */
    MoneyVisibility money(String callerUserId, String workspaceId);

    /**
     * Routes that are money and nothing else (finance: invoices, payments, PDF, billing profiles; the task xlsx export):
     * {@code VIEW_MONEY} must reach the whole workspace, else 1615. Called AFTER the route's existing role guard.
     */
    void requireWorkspaceMoney(String callerUserId, String workspaceId);
}
