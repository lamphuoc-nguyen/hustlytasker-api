-- Velox agency settings, "Team permissions": per-workspace review policies. One row per workspace, created on first
-- save; a workspace with no row uses the defaults below (today's behaviour: only admins send work to the client).
--   extendedEditorPermissions  — the task's assigned editor may Approve & send their own cut to the client.
--   supervisorReviewEveryRound — even then, once a cut has been with the client, every later round goes back through a
--                                supervisor (admin) before it is sent again.
CREATE TABLE "WorkspaceSettings" (
    "workspaceId"                text PRIMARY KEY REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "extendedEditorPermissions"  boolean   NOT NULL DEFAULT false,
    "supervisorReviewEveryRound" boolean   NOT NULL DEFAULT true,
    "updatedById"                text,
    "updatedAt"                  timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
