-- E2 fix: rollover was deriving the payroll cycle by parsing the display name ("Tháng M/YYYY"),
-- inherited debt from the legacy Next.js app. Add structured columns as the source of truth;
-- backfill existing rows that already follow the legacy naming convention.
ALTER TABLE "Workspace" ADD COLUMN "cycleMonth" integer;
ALTER TABLE "Workspace" ADD COLUMN "cycleYear" integer;

UPDATE "Workspace"
SET "cycleMonth" = (regexp_match(name, '^Tháng (\d{1,2})/(\d{4})$'))[1]::integer,
    "cycleYear" = (regexp_match(name, '^Tháng (\d{1,2})/(\d{4})$'))[2]::integer
WHERE name ~ '^Tháng (\d{1,2})/(\d{4})$';

-- D1/E1 fix: application-level duplicate-name check (findFirst then insert) is not atomic and
-- can race under a double-submit. Partial unique index makes the DB the source of truth for
-- "no two ACTIVE workspaces share a name within a Profile" — SOFT_DELETED rows are excluded so a
-- trashed workspace's name can be reused.
CREATE UNIQUE INDEX "Workspace_profileId_name_active_key" ON "Workspace" ("profileId", name) WHERE status = 'ACTIVE';
