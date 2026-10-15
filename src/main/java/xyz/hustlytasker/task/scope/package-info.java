/**
 * Video review 2026-10-14, round R2 (SPEC.md §3.2) — the ONE server-side scope every view, aggregate, chart and export of
 * Workload / Calendar / Analytics reads through, and the money visibility every task payload is masked with (D6, P04–P06,
 * P08).
 *
 * <p>{@link xyz.hustlytasker.task.scope.ViewScopeResolver#resolve} = the caller's effective scope for one view
 * ({@code tenant::access}) ∩ the project / subfolder being viewed. A location outside the grant is the same as an OFF view:
 * 1615, no data, nothing to probe. {@link xyz.hustlytasker.task.scope.ResolvedViewScope} carries the predicate every
 * consumer applies IN SQL (never by filtering a full result in Java).
 *
 * <p>Named interface {@code task::scope}: {@code analytics} (Workload, Leaderboard), {@code finance} (money gate) and
 * {@code payroll} (the xlsx export's money gate) depend on it; the implementation stays in {@code task.service.impl}.
 * No type of {@code tenant::access} leaks through this package's API, so the consumers need no edge to it.
 */
@org.springframework.modulith.NamedInterface("scope")
package xyz.hustlytasker.task.scope;
