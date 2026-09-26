-- VX-TASK-COLUMN-MENU-001 — custom columns on a project's task list. The six types are the ones the design's
-- "Add column" menu offers: Text, Number, Date, Link / Raw files, Select, Checkbox.
--
-- WHERE A COLUMN LIVES: on the project (a Client row), like its links and its brief — not on the workspace. A
-- workspace in Velox is a period, and a column the team invented ("Platform", "Hook type") is meant to outlive the
-- month it was invented in. The tasks it describes stay workspace-scoped; only the definition is project-level.
--
-- WHAT A VALUE IS: one text column for every type, written in a fixed shape per type (a number as its digits, a date
-- as yyyy-MM-dd, a checkbox as true/false, a select as one of the options, a link as a full http(s) address). The
-- service is the only writer and validates per type; storing six typed columns would mean six nullable columns and a
-- CHECK nobody can read. A column's type can't be changed afterwards, so a stored value is never reinterpreted.
CREATE TABLE "TaskColumn" (
    id            text PRIMARY KEY,
    "clientId"    integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    -- Copied from the client, like "ClientLink": the row sits on the profile tenant axis.
    "profileId"   text      NOT NULL,
    name          text      NOT NULL,
    type          text      NOT NULL CONSTRAINT "TaskColumn_type_check"
        CHECK (type IN ('TEXT', 'NUMBER', 'DATE', 'LINK', 'SELECT', 'CHECKBOX')),
    -- SELECT only: the choices, in order, as a JSON array of strings. Null for every other type.
    options       jsonb,
    "sortOrder"   integer   NOT NULL DEFAULT 0,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Two columns with the same name in one list are a guessing game — case-insensitive unique per project.
CREATE UNIQUE INDEX "TaskColumn_clientId_name_key" ON "TaskColumn" ("clientId", lower(name));
CREATE INDEX "TaskColumn_profileId_clientId_idx" ON "TaskColumn" ("profileId", "clientId");

CREATE TABLE "TaskColumnValue" (
    id            text PRIMARY KEY,
    "columnId"    text      NOT NULL REFERENCES "TaskColumn" (id) ON DELETE CASCADE,
    -- Deleting a task takes its values with it, the same way its comments go.
    "taskId"      text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    "profileId"   text      NOT NULL,
    value         text      NOT NULL,
    "updatedById" text,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- One value per task per column: the upsert path depends on it.
CREATE UNIQUE INDEX "TaskColumnValue_columnId_taskId_key" ON "TaskColumnValue" ("columnId", "taskId");
-- "Every value on this task" — the task list reads it per page of tasks.
CREATE INDEX "TaskColumnValue_taskId_idx" ON "TaskColumnValue" ("taskId");
