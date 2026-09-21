-- Velox Discussions page (VX-D30): the project discussion (V40) becomes one kind of channel among three.
--   PROJECT channel — (clientId, audience TEAM): the team's talk about a project or campaign (the dock).
--   CLIENT channel  — (clientId, audience CLIENT): a brand's conversation the client also reads and writes from its
--                      portal. Only on a root client (brand): a portal link is issued for the brand.
--   DIRECT message  — (dmKey): two teammates; dmKey = the two user ids sorted and joined with ':'.
-- A message belongs to exactly one: a client id, or a dmKey.

ALTER TABLE "ProjectMessage"
    ALTER COLUMN "clientId" DROP NOT NULL,
    ADD COLUMN "dmKey"          text,
    ADD COLUMN audience         text NOT NULL DEFAULT 'TEAM'
        CONSTRAINT "ProjectMessage_audience_check" CHECK (audience IN ('TEAM', 'CLIENT')),
    -- Who wrote it: a teammate (authorId) or the client through a portal link (viaShareLinkId, authorLabel).
    ADD COLUMN "authorKind"     text NOT NULL DEFAULT 'TEAM'
        CONSTRAINT "ProjectMessage_authorKind_check" CHECK ("authorKind" IN ('TEAM', 'CLIENT')),
    ADD COLUMN "viaShareLinkId" text,
    -- Shown for a client author: the guest's email for a guest link, else the brand's name. A snapshot, not a join.
    ADD COLUMN "authorLabel"    text,
    -- [clientId, ...] — brands/projects referenced with '#', like taskRefs.
    ADD COLUMN "clientRefs"     jsonb,
    ADD CONSTRAINT "ProjectMessage_one_channel_check" CHECK (("clientId" IS NULL) <> ("dmKey" IS NULL)),
    -- Clients only ever write into their brand's CLIENT channel; direct messages are team-only.
    ADD CONSTRAINT "ProjectMessage_client_author_check" CHECK ("authorKind" = 'TEAM' OR audience = 'CLIENT');

CREATE INDEX "ProjectMessage_dm_created_idx" ON "ProjectMessage" ("dmKey", "createdAt") WHERE "dmKey" IS NOT NULL;
CREATE INDEX "ProjectMessage_profile_created_idx" ON "ProjectMessage" ("profileId", "createdAt");

-- Read marks follow the same channel identity.
ALTER TABLE "ProjectDiscussionRead"
    ALTER COLUMN "clientId" DROP NOT NULL,
    ADD COLUMN "dmKey"  text,
    ADD COLUMN audience text NOT NULL DEFAULT 'TEAM',
    DROP CONSTRAINT "ProjectDiscussionRead_client_user_key",
    ADD CONSTRAINT "ProjectDiscussionRead_one_channel_check" CHECK (("clientId" IS NULL) <> ("dmKey" IS NULL));
CREATE UNIQUE INDEX "ProjectDiscussionRead_channel_user_key"
    ON "ProjectDiscussionRead" ("userId", COALESCE("clientId", -1), COALESCE("dmKey", ''), audience);
