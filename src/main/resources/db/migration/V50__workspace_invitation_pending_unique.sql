-- OC D1 (OPEN_ITEMS N54, Q-OC-13 = a): the V1 unique index on "WorkspaceInvitation" (workspaceId, invitedUserId, status)
-- came from Prisma's @@unique and covers EVERY status. The legacy app never hit it because it hard-deleted invitation rows;
-- the Java app keeps them as history, so the SECOND time one (workspace, user) pair lands in the same terminal status
-- collides: a second decline or revoke fails, and a second expiry makes re-invite report a false 409 (the pair can never
-- be invited again).
--
-- The only invariant the code relies on is "one OPEN invitation per pair" — that is what every
-- findBy…AndStatus(PENDING) lookup and the INVITATION_RACE_CONFLICT backstop in createOrReinvite assume. So the index
-- becomes partial on PENDING and history rows (ACCEPTED / DECLINED / EXPIRED / REVOKED) are unlimited.
--
-- Cannot fail on existing data: the old index already forbade two PENDING rows per pair, and this one is strictly
-- narrower. Lookups keep using "WorkspaceInvitation_workspaceId_status_idx" (status is a bound parameter, so the
-- planner would not pick a partial index anyway).
DROP INDEX IF EXISTS "WorkspaceInvitation_workspaceId_invitedUserId_status_key";

CREATE UNIQUE INDEX "WorkspaceInvitation_workspaceId_invitedUserId_pending_key"
    ON "WorkspaceInvitation" ("workspaceId", "invitedUserId")
    WHERE status = 'PENDING';
