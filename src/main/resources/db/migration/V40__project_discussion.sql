-- Velox project discussion dock (VX-D29): the team's conversation about one project, per agency (Profile) like HQ —
-- a project's tasks span workspaces (periods), its talk shouldn't reset with each one. Team only: clients and guests
-- never read it (the portal has its own task comments).

CREATE TABLE "ProjectMessage" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "clientId"  integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "authorId"  text,
    -- Plain text; the app renders its own small markup (**bold**, _italic_, `code`) — never stored HTML.
    body        text      NOT NULL,
    -- ["userId", ...] — teammates @mentioned (each got a notification when it was sent).
    mentions    jsonb,
    -- ["taskId", ...] — tasks referenced as chips; titles are read live, so a rename shows everywhere.
    "taskRefs"  jsonb,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- Deleted by its author: gone from the thread, the row kept for the record.
    "deletedAt" timestamp
);
CREATE INDEX "ProjectMessage_client_created_idx" ON "ProjectMessage" ("clientId", "createdAt");

-- How far each person has read a project's discussion — the dock button's unread count.
CREATE TABLE "ProjectDiscussionRead" (
    id           text PRIMARY KEY,
    "profileId"  text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "clientId"   integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "userId"     text      NOT NULL,
    "lastReadAt" timestamp NOT NULL,
    CONSTRAINT "ProjectDiscussionRead_client_user_key" UNIQUE ("clientId", "userId")
);
