/**
 * Video review 2026-10-14, round R0 (SPEC.md §2.1) — who may see the Workload / Calendar / Analytics views, money, and edit
 * Brief / Links / Client contacts, per person and per workspace (D1, D6).
 *
 * <p>The named interface is the READ side only: {@link xyz.hustlytasker.tenant.access.EffectiveAccessService} and the value
 * types it returns. Other modules (R2: {@code task::scope}, finance, payroll) depend on {@code tenant::access}; the tables,
 * repositories and the write service stay internal to {@code tenant}.
 */
@org.springframework.modulith.NamedInterface("access")
package xyz.hustlytasker.tenant.access;
