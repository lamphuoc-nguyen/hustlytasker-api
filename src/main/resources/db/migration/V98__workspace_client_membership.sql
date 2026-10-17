-- Video review 2026-10-16: the Profile is the user-facing Workspace; its former workspaces are root folders.
-- Retain every original workspace/task/period/content id and permission boundary. This is navigation membership,
-- not ownership: a profile-wide Client can be present in several folders without being cloned or moved.
CREATE TABLE IF NOT EXISTS "WorkspaceClientMembership" (
    "workspaceId" text NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "clientId" integer NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "profileId" text NOT NULL,
    origin text NOT NULL,
    "createdById" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY ("workspaceId", "clientId"),
    CONSTRAINT "WorkspaceClientMembership_origin_check"
      CHECK (origin IN ('LEGACY_TASK', 'LEGACY_FOLDER', 'USER_CREATED', 'EXPLICIT_ADD'))
);
CREATE INDEX IF NOT EXISTS "WorkspaceClientMembership_profileId_idx"
    ON "WorkspaceClientMembership" ("profileId", "workspaceId");

-- Only grounded work belongs to a legacy month. Neither Client.workspaceId (creation lineage) nor V91's
-- all-workspace copies of Brief/Links/Contacts proves membership. Empty ambiguous Clients remain in Client and
-- are discoverable in the permission-checked Add existing picker. Ancestors are expanded by the read query.
INSERT INTO "WorkspaceClientMembership" ("workspaceId", "clientId", "profileId", origin)
SELECT DISTINCT t."workspaceId", t."clientId", w."profileId", 'LEGACY_TASK'
FROM "Task" t JOIN "Workspace" w ON w.id = t."workspaceId"
JOIN "Client" c ON c.id = t."clientId" AND c."profileId" = w."profileId"
WHERE w."profileId" IS NOT NULL
ON CONFLICT ("workspaceId", "clientId") DO NOTHING;

INSERT INTO "WorkspaceClientMembership" ("workspaceId", "clientId", "profileId", origin)
SELECT DISTINCT f."workspaceId", f."clientId", w."profileId", 'LEGACY_FOLDER'
FROM "ProjectFolder" f JOIN "Workspace" w ON w.id = f."workspaceId"
JOIN "Client" c ON c.id = f."clientId" AND c."profileId" = w."profileId"
WHERE w."profileId" IS NOT NULL AND f."deletedAt" IS NULL
ON CONFLICT ("workspaceId", "clientId") DO NOTHING;
