-- Velox project page, "Folders" view: subfolders that organise a project's tasks (by wave or by content —
-- "Production", "Client revisions"). Deliberately NOT the Storage folders ("ReviewFolder"), which hold raw
-- files: a project folder groups deliverables (tasks), it holds no files of its own.
-- A project is a Client row for now (a campaign is a sub-client), so a folder hangs off "clientId"; it is
-- also per workspace, like the tasks it groups, and goes away with either (ON DELETE CASCADE).
-- One level deep: no parent column.
CREATE TABLE "ProjectFolder" (
    id            text PRIMARY KEY,
    "workspaceId" text      NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "clientId"    integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    name          text      NOT NULL,
    "sortOrder"   integer   NOT NULL DEFAULT 0,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Two folders named alike in one project are the ambiguity the spec warns about — case-insensitive unique.
CREATE UNIQUE INDEX "ProjectFolder_workspaceId_clientId_name_key"
    ON "ProjectFolder" ("workspaceId", "clientId", lower(name));

-- A task sits in at most one folder of its own project. Deleting the folder un-files its tasks, never deletes them.
ALTER TABLE "Task"
    ADD COLUMN "projectFolderId" text REFERENCES "ProjectFolder" (id) ON DELETE SET NULL;

CREATE INDEX "Task_projectFolderId_idx" ON "Task" ("projectFolderId") WHERE "projectFolderId" IS NOT NULL;
