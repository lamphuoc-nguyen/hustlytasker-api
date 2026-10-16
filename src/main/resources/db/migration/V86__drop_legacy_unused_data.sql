-- Preserve the legacy values before retiring their active schema.
-- Deploy only where V86 has NOT been applied. Never repair an existing V86 checksum.
-- Flyway executes this PostgreSQL migration in one transaction: any copy/drop failure
-- rolls back both the archive and the schema changes. Stop application writes first.
-- Copying needs disk space and takes time proportional to the legacy tables and Task.
-- This archive is not an automatic rollback and does not replace a verified backup.
-- No foreign keys: later application deletes must not cascade into this snapshot.
-- Deliberately fail on an existing archive or missing source instead of silently
-- accepting a partial snapshot or overwriting an earlier recovery copy.
LOCK TABLE "ErrorLog", "ErrorDictionary", "PayrollLock", "BonusConfig", "MonthlyRank", "Task"
    IN ACCESS EXCLUSIVE MODE;

CREATE TABLE "LegacyV86Archive" (
    "sourceTable" text NOT NULL,
    "sourceId" text NOT NULL,
    "rowData" jsonb NOT NULL,
    PRIMARY KEY ("sourceTable", "sourceId")
);

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'ErrorLog', id::text, to_jsonb(source) FROM "ErrorLog" source;

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'ErrorDictionary', id::text, to_jsonb(source) FROM "ErrorDictionary" source;

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'PayrollLock', id::text, to_jsonb(source) FROM "PayrollLock" source;

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'BonusConfig', id::text, to_jsonb(source) FROM "BonusConfig" source;

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'MonthlyRank', id::text,
    jsonb_build_object('id', id, 'totalPenalty', "totalPenalty", 'errorRate', "errorRate", 'rank', rank)
FROM "MonthlyRank";

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'Task', id::text, jsonb_build_object('id', id, 'isPenalized', "isPenalized") FROM "Task";

-- 1) Error log and its dictionary ("ErrorLog"."errorId" points at "ErrorDictionary": the log goes first).
DROP TABLE IF EXISTS "ErrorLog";
DROP TABLE IF EXISTS "ErrorDictionary";

-- 2) The old cycle lock and the one foreign key that points at it.
ALTER TABLE IF EXISTS "MonthlyRank" DROP CONSTRAINT IF EXISTS "MonthlyRank_payrollLockId_fkey";
DROP TABLE IF EXISTS "PayrollLock";

-- 3) The old three-cell bonus settings (copied into "BonusTier" by V83).
DROP TABLE IF EXISTS "BonusConfig";

-- 4) Penalty and grade columns of the per-editor summary.
DROP INDEX IF EXISTS "MonthlyRank_rank_idx";
ALTER TABLE IF EXISTS "MonthlyRank"
    DROP COLUMN IF EXISTS "totalPenalty",
    DROP COLUMN IF EXISTS "errorRate",
    DROP COLUMN IF EXISTS rank;

-- 5) The penalty flag of the task.
ALTER TABLE IF EXISTS "Task" DROP COLUMN IF EXISTS "isPenalized";
