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
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository",
        }
)
package xyz.hustlytasker.hq;
