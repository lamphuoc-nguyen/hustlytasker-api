// Velox onboarding checklist (VX-E02, 2026-09-21) — "from an empty account to the first review round", worked out from
// what the agency has actually done (a brand, a delivered cut, a way in for the client, the client's first reaction).
// Read-only and owns no table: one aggregate query over other modules' tables, so the checklist can never disagree
// with the work itself and there is no progress to save or lose. Nothing depends on `onboarding`.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::service",
                "common::exception",
                "common::dto-response"
        }
)
package xyz.hustlytasker.onboarding;
