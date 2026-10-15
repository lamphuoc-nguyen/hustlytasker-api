-- R4 / D3 / D7 / owner Q3-Q5. Additive preparation only: no parent content, task, invite,
-- share or media row is rewritten. Existing folders wait for an explicit setup/activation.
CREATE TABLE IF NOT EXISTS "FolderTransitionRun" (
    key text PRIMARY KEY, "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE "ProjectFolder"
    ADD COLUMN IF NOT EXISTS "resourceMode" text NOT NULL DEFAULT 'INDEPENDENT',
    ADD COLUMN IF NOT EXISTS "activatedAt" timestamp,
    ADD COLUMN IF NOT EXISTS "activatedById" text,
    ADD COLUMN IF NOT EXISTS "deletedAt" timestamp,
    ADD COLUMN IF NOT EXISTS "deletedById" text;
UPDATE "ProjectFolder" SET "resourceMode" = 'PENDING'
 WHERE NOT EXISTS (SELECT 1 FROM "FolderTransitionRun" WHERE key = 'V93');
INSERT INTO "FolderTransitionRun"(key) VALUES ('V93') ON CONFLICT DO NOTHING;
DROP INDEX IF EXISTS "ProjectFolder_workspaceId_clientId_name_key";
CREATE UNIQUE INDEX IF NOT EXISTS "ProjectFolder_workspaceId_clientId_name_key"
    ON "ProjectFolder" ("workspaceId", "clientId", lower(name)) WHERE "deletedAt" IS NULL;
CREATE UNIQUE INDEX IF NOT EXISTS "ProjectFolder_id_workspace_key" ON "ProjectFolder" (id, "workspaceId");

CREATE TABLE IF NOT EXISTS "ProjectFolderBrief" (
    "projectFolderId" text PRIMARY KEY,
    "workspaceId" text NOT NULL,
    content text, revision bigint NOT NULL DEFAULT 0,
    "updatedById" text, "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "copiedFromClientId" integer, "copyOperationId" text,
    FOREIGN KEY ("projectFolderId", "workspaceId") REFERENCES "ProjectFolder" (id, "workspaceId") ON DELETE CASCADE
);
CREATE TABLE IF NOT EXISTS "ProjectFolderLink" (
    id text PRIMARY KEY, "projectFolderId" text NOT NULL, "workspaceId" text NOT NULL,
    url text NOT NULL, label text NOT NULL, access text NOT NULL DEFAULT 'VIEW',
    "sortOrder" integer NOT NULL DEFAULT 0, "createdById" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deletedAt" timestamp, "copiedFromLinkId" text, "copyOperationId" text,
    FOREIGN KEY ("projectFolderId", "workspaceId") REFERENCES "ProjectFolder" (id, "workspaceId") ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS "ProjectFolderLink_folder_idx" ON "ProjectFolderLink" ("projectFolderId", "sortOrder");
CREATE TABLE IF NOT EXISTS "ProjectFolderPage" (
    id text PRIMARY KEY, "projectFolderId" text NOT NULL, "workspaceId" text NOT NULL,
    kind text NOT NULL, section text NOT NULL DEFAULT 'MANAGEMENT', title text NOT NULL, content text,
    "createdById" text, "updatedById" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deletedAt" timestamp, "copiedFromPageId" text, "copyOperationId" text,
    FOREIGN KEY ("projectFolderId", "workspaceId") REFERENCES "ProjectFolder" (id, "workspaceId") ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS "ProjectFolderPage_folder_idx" ON "ProjectFolderPage" ("projectFolderId", "createdAt");
ALTER TABLE "ClientContact"
    ADD COLUMN IF NOT EXISTS "projectFolderId" text REFERENCES "ProjectFolder" (id) ON DELETE RESTRICT,
    ADD COLUMN IF NOT EXISTS "copiedFromContactId" text,
    ADD COLUMN IF NOT EXISTS "copyOperationId" text;
CREATE INDEX IF NOT EXISTS "ClientContact_projectFolderId_idx" ON "ClientContact" ("projectFolderId") WHERE "projectFolderId" IS NOT NULL;
ALTER TABLE "ReviewFolder" ADD COLUMN IF NOT EXISTS "projectFolderId" text REFERENCES "ProjectFolder" (id) ON DELETE RESTRICT;
CREATE UNIQUE INDEX IF NOT EXISTS "ReviewFolder_projectFolderId_key" ON "ReviewFolder" ("projectFolderId")
    WHERE "projectFolderId" IS NOT NULL AND "deletedAt" IS NULL;

-- Preserve the exact task/contact audience already authorized before activation. New invitations use
-- folder contacts only. This snapshot never creates an invite, token, session, unlock or notification.
CREATE TABLE IF NOT EXISTS "FolderExistingInvite" (
    "projectFolderId" text NOT NULL REFERENCES "ProjectFolder" (id) ON DELETE CASCADE,
    "inviteId" text NOT NULL REFERENCES "ClientInvite" (id) ON DELETE CASCADE,
    "taskId" text NOT NULL, "contactId" text NOT NULL, "workspaceId" text NOT NULL,
    "capturedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY ("projectFolderId", "inviteId")
);
CREATE TABLE IF NOT EXISTS "FolderTransitionInventory" (
    id text PRIMARY KEY, "runKey" text NOT NULL, phase text NOT NULL,
    "projectFolderId" text NOT NULL, "workspaceId" text NOT NULL, "clientId" integer NOT NULL,
    counts jsonb NOT NULL, manifest jsonb NOT NULL,
    "capturedById" text, "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE ("runKey", phase, "projectFolderId")
);
CREATE TABLE IF NOT EXISTS "FolderCopyOperation" (
    id text PRIMARY KEY, "workspaceId" text NOT NULL, "projectFolderId" text NOT NULL REFERENCES "ProjectFolder" (id),
    "sourceClientId" integer NOT NULL, "requestedById" text NOT NULL,
    "idempotencyKey" text NOT NULL, "selectionHash" text NOT NULL, "sourceHash" text NOT NULL,
    selection jsonb NOT NULL, status text NOT NULL,
    "beforeSnapshot" jsonb, "afterSnapshot" jsonb,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "appliedAt" timestamp, "revertedAt" timestamp, "revertedById" text,
    UNIQUE ("workspaceId", "requestedById", "idempotencyKey")
);
CREATE TABLE IF NOT EXISTS "FolderCopyItem" (
    id text PRIMARY KEY, "operationId" text NOT NULL REFERENCES "FolderCopyOperation" (id) ON DELETE CASCADE,
    section text NOT NULL, "sourceId" text NOT NULL, "targetId" text, outcome text NOT NULL,
    message text, "copiedHash" text, "beforeContent" jsonb,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE ("operationId", section, "sourceId")
);

-- Own discussion, scoped by a workspace folder. Project discussion remains untouched and there is no fallback.
CREATE TABLE IF NOT EXISTS "ProjectFolderMessage" (
    id text PRIMARY KEY, "projectFolderId" text NOT NULL, "workspaceId" text NOT NULL,
    "authorId" text NOT NULL, body text NOT NULL, "replyToId" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "deletedAt" timestamp,
    FOREIGN KEY ("projectFolderId", "workspaceId") REFERENCES "ProjectFolder" (id, "workspaceId") ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS "ProjectFolderMessage_thread_idx" ON "ProjectFolderMessage" ("projectFolderId", "createdAt", id);
CREATE TABLE IF NOT EXISTS "ProjectFolderDiscussionRead" (
    "projectFolderId" text NOT NULL REFERENCES "ProjectFolder" (id) ON DELETE CASCADE,
    "userId" text NOT NULL, "lastReadAt" timestamp NOT NULL,
    PRIMARY KEY ("projectFolderId", "userId")
);

ALTER TABLE "ProjectFolderMessage"
    ADD COLUMN IF NOT EXISTS "mentionIds" jsonb NOT NULL DEFAULT '[]',
    ADD COLUMN IF NOT EXISTS "taskIds" jsonb NOT NULL DEFAULT '[]',
    ADD COLUMN IF NOT EXISTS "projectIds" jsonb NOT NULL DEFAULT '[]';
