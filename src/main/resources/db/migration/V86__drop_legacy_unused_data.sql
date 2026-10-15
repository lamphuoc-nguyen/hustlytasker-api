-- Payroll period, round E (QA-OUTPUT/BAO-CAO-KY-LUONG.md §8 question 2 = B, owner decision of 2026-10-13): the legacy data
-- that nothing reads any more is dropped for good. V84 stays unused (a version gap is fine for Flyway).
--
-- What goes:
--   - "ErrorLog" and "ErrorDictionary": the error log and its dictionary (penalty points). Removed from the app in round A2
--     (owner Q3 of 2026-10-12): no entity, no route, no report reads them.
--   - "PayrollLock": the lock of the old "workspace = month" cycle. V80 turned it into "PayrollPeriod" (a locked row makes
--     its period LOCKED, "lockedAt" / "lockedById" copied); nothing has read or written it since round A. Its only
--     dependent, the foreign key "MonthlyRank_payrollLockId_fkey", goes first. The column "MonthlyRank"."payrollLockId" stays
--     (not part of the decision): legacy values keep the old lock ids, new rows leave it NULL.
--   - "BonusConfig": the three fixed top-1/2/3 cells. V83 copied each row into "BonusTier" (tiers 1-3, switches and percents
--     as they were); the "Bonus tiers" screen reads and writes "BonusTier" only.
--   - "MonthlyRank"."totalPenalty", "errorRate" and rank (the A-D grade), with the index "MonthlyRank_rank_idx": unmapped since
--     round A2 (owner Q3 + Q6), new rows only got the column defaults. The rest of "MonthlyRank" (the pay summary a Lock
--     writes: "baseVnd", "totalTasks", "payoutCurrency" ...) stays.
--   - "Task"."isPenalized": the per-task penalty flag, never read or returned since round A2.
--
-- What stays, untouched: "Payroll" (every legacy PAID row exactly as it is, amounts included), "MonthlyBonus", the other
-- "MonthlyRank" columns, "PayrollPeriod", "PayrollPeriodItem", "BonusTier", and the "AuditLog" rows that name these tables
-- or actions (history: the audit screen still labels them).
--
-- IRREVERSIBLE. The dropped rows are not copied anywhere: the production backup taken right before the deploy (deploy step 1)
-- is the only copy left afterwards. There is no manual undo; the way back is restoring that backup.
--
-- Runs in both deploy paths: inside the cutover chain (V2..V86 on the legacy Prisma schema, first boot with the Flyway
-- baseline) and on a database already at V85. Every statement is IF EXISTS, so a database that never had one of these objects
-- passes. No CASCADE on purpose: an unknown dependent (a view or a foreign key created outside the migrations) stops the
-- migration with an error instead of being dropped silently.
--
-- Lock footprint: one transaction, metadata only. DROP COLUMN rewrites no row and fires no trigger, so no "Task"."updatedAt"
-- moves (the V51 touch trigger stays as it is). DROP TABLE / DROP CONSTRAINT also lock, briefly, the tables the dropped
-- foreign keys point at ("Task", "User", "Workspace", "Profile", "MonthlyRank"): run with the app stopped, as planned for the
-- cutover. The space of the dropped columns is reclaimed as rows are rewritten later (or by VACUUM FULL), not here.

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
