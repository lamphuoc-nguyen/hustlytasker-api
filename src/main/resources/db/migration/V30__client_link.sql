-- Velox project page, "Links & external resources": external material for a project (Drive folders,
-- moodboards, reference accounts) kept on the project instead of scattered through chat.
-- A project is a Client row for now (a campaign is a sub-client), so links hang off "Client".
-- "profileId" is copied from the client so the row sits on the profile tenant axis like "Client" itself.
-- "access" records what the link grants (view-only vs edit) so staff know before opening it.
CREATE TABLE "ClientLink" (
    id            text PRIMARY KEY,
    "clientId"    integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "profileId"   text      NOT NULL,
    url           text      NOT NULL,
    label         text      NOT NULL,
    access        text      NOT NULL DEFAULT 'VIEW' CONSTRAINT "ClientLink_access_check" CHECK (access IN ('VIEW', 'EDIT')),
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "ClientLink_clientId_idx" ON "ClientLink" ("clientId");
