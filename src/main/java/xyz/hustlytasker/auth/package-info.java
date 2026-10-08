@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "user::entity",
                "user::service",
                "user::dto-response",
                "common::exception",
                "common::dto-response",
                "common::util",
                // OC D11 (2026-09-22): port audit chung thay `auth::audit` (P8 C) — `portal` implement một lần (common/audit).
                "common::audit"
        }
)
package xyz.hustlytasker.auth;
