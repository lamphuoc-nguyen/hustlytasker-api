// Velox project discussion (VX-D29, 2026-09-21) — the team's conversation about one project, docked on the project
// page. Owns ProjectMessage and ProjectDiscussionRead. Per agency (Profile), team only (ProfileRole USER and up).
// Reads the project (client), referenced tasks and people; tells mentioned teammates through notification. Nothing
// depends on `discussion`.
@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
                "tenant::entity",
                "tenant::repository",
                "tenant::service",
                "tenant::quota",
                "user::entity",
                "user::repository",
                "client::entity",
                "client::repository",
                "task::entity",
                "task::repository",
                "task::service",
                "notification::entity",
                "notification::service",
                "common::entity",
                "common::exception",
                "common::dto-response",
                "common::repository"
        }
)
package xyz.hustlytasker.discussion;
