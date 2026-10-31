-- Agency invites (owner decision 2026-10-31): someone is invited once, into the agency, and sees only the tasks assigned to
-- them; assigning a task adds them to that task's folder. Contract: QA-OUTPUT/agency-invite/API-CONTRACT.md.
--
-- "ProfileInvitation"              An invitation into a Profile, with no folder. A table of its own rather than a nullable
--                                  "WorkspaceInvitation"."workspaceId": that table is workspace-scoped (WorkspaceScopedEntity,
--                                  every query filters it) and its pending index is per workspace. Same shape otherwise,
--                                  same history-is-kept rule, same one-open-invitation-per-pair index as V50.
-- "WorkspaceMember"."assignedOnly" The person is in this folder because a task was assigned to them: they see only their own
--                                  tasks here, never the folder's marketplace. A folder invite clears it. Existing members
--                                  keep what they see today (false).
--
-- Additive. lock_timeout bounds the brief ACCESS EXCLUSIVE lock of the ALTER, as in V101.
--
-- Rollback (manual): ALTER TABLE "WorkspaceMember" DROP COLUMN "assignedOnly"; DROP TABLE "ProfileInvitation";
--                    DELETE FROM flyway_schema_history WHERE version = '109';
-- together with the API from before this migration.

SET LOCAL lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS "ProfileInvitation" (
    id              text PRIMARY KEY,
    "profileId"     text NOT NULL REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    "invitedUserId" text NOT NULL REFERENCES "User" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    "invitedById"   text NOT NULL REFERENCES "User" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    status          text NOT NULL DEFAULT 'PENDING',
    message         text,
    "expiresAt"     timestamp(3) NOT NULL,
    "respondedAt"   timestamp(3),
    "createdAt"     timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"     timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS "ProfileInvitation_profileId_invitedUserId_pending_key"
    ON "ProfileInvitation" ("profileId", "invitedUserId")
    WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS "ProfileInvitation_invitedUserId_status_idx" ON "ProfileInvitation" ("invitedUserId", status);
CREATE INDEX IF NOT EXISTS "ProfileInvitation_profileId_status_idx" ON "ProfileInvitation" ("profileId", status);

ALTER TABLE "WorkspaceMember" ADD COLUMN IF NOT EXISTS "assignedOnly" boolean NOT NULL DEFAULT false;
