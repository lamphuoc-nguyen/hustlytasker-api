-- The task view's "Project file" tab (Timeliner parity): the editing project behind a deliverable — a Premiere,
-- After Effects, Resolve, Photoshop or Illustrator file, or a zip of the project folder — backed up to R2 so anyone on
-- the team can pick the edit up. Every upload is kept; the newest READY row is the current one, the rest are backups.
-- "profileId" is the agency (the task's workspace owner) so the row sits on the profile tenant axis and its bytes count
-- towards the plan's storage like review media and HQ files.
CREATE TABLE "TaskProjectFile" (
    id             text PRIMARY KEY,
    "taskId"       text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    "profileId"    text      NOT NULL,
    "fileName"     text      NOT NULL,
    "contentType"  text,
    "sizeBytes"    bigint    NOT NULL DEFAULT 0,
    "r2Key"        text      NOT NULL,
    -- PENDING until the browser's PUT is confirmed, then READY. Only READY rows are listed and counted.
    status         text      NOT NULL DEFAULT 'PENDING'
                             CONSTRAINT "TaskProjectFile_status_check" CHECK (status IN ('PENDING', 'READY')),
    "uploadedById" text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "TaskProjectFile_taskId_createdAt_idx" ON "TaskProjectFile" ("taskId", "createdAt" DESC);
CREATE INDEX "TaskProjectFile_profileId_status_idx" ON "TaskProjectFile" ("profileId", status);

-- The rest of the handoff: footage and anything else the next editor needs (a JSON array of {"label","url"}), and
-- notes. One row per task, written the first time someone saves either.
CREATE TABLE "TaskHandoff" (
    "taskId"      text PRIMARY KEY REFERENCES "Task" (id) ON DELETE CASCADE,
    "profileId"   text      NOT NULL,
    notes         text      NOT NULL DEFAULT '',
    links         text      NOT NULL DEFAULT '[]',
    "updatedById" text,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
