// Velox HQ (VX-D21, 2026-09-20) — the agency's internal boards and their folders. Owns two tables: HqFolder, HqBoard.
// Per agency (Profile), team only (ProfileRole USER and up — a CLIENT-role member never gets in). Reads the caller's
// role through tenant::service and creator names through user; nothing depends on `hq`.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "tenant::quota",
                "user::entity",
                "user::repository",
                // VX-D23 item page: "Notify team" (in-app notification), files in R2 like review media, and the plan's
                // storage check. None of these modules depends on `hq` — `billing` only knows its own port, which
                // `hq` implements (HqStorageUsageAdapter), the same shape as review's.
                "notification::entity",
                "notification::service",
                "billing::service",
                "review::storage",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
        }
)
package xyz.hustlytasker.hq;
