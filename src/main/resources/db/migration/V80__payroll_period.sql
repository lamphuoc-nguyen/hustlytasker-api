-- Payroll period, round A (QA-OUTPUT/KE-HOACH-KY-LUONG.md §3, §4.2; owner approval 2026-10-12).
--
-- A pay period is now an entity of its own, owned by a workspace and detached from the folder tree: every task carries the
-- period it is paid (and later billed) in, several periods can be open at once, a period goes OPEN -> LOCKED -> CLOSED and
-- is identified by its id, never by its name (renaming never reopens anything — the legacy app's bug).
--
-- 1) "PayrollPeriod". Unique per workspace by lower(name). "The newest open period" (default for new tasks) is the OPEN
--    row with the greatest "createdAt" (tie: greatest id). "legacyMonth"/"legacyYear" keep the old cycle a legacy period
--    stands for, so history stays joinable; they are never set on a period created by the app.
-- 2) "Task"."payrollPeriodId" — text, FK ON DELETE RESTRICT (a period holding tasks cannot be deleted), index
--    ("workspaceId", "payrollPeriodId") like every other per-workspace task filter. Written at creation and by
--    TaskRepository.casSetPayrollPeriod only.
-- 3) Legacy data, nothing lost, nothing CLOSED (the owner closes legacy periods by hand after checking them):
--    - every workspace gets ONE period of its own, for its OWN CYCLE: "cycleMonth"/"cycleYear" when both are set; else the
--      cycle the legacy app derived from the workspace name (its extractPayrollCycle: the first "M / YYYY" anywhere in the
--      name, month 1-12, year 2020-2099 — V4 only parsed the strict "Tháng M/YYYY"); else, when every legacy pay row of the
--      workspace (other than the 0/0 ones below) carries ONE (month, year), that one (the legacy app's "current month"
--      fallback); else none. Named after the cycle in English ("September 2026"), "Period 1" when there is none;
--    - EVERY task of the workspace (archived and cancelled ones included) gets that period — the old model was
--      "workspace = month", so the workspace's tasks are that month's tasks (plan §5 H1: a new period never re-pays them);
--    - rows keyed month = 0 / year = 0 (the legacy app wrote that key from 2026-04-01 until its fixes of 2026-05-08 —
--      PayrollLock, MonthlyBonus, MonthlyRank — and 2026-06-20 — Payroll) belong to the workspace's OWN cycle: they join its
--      period, unless the same editor already has a row of that table in the own cycle (for "Payroll": a PAID row next to a
--      PAID row — one PAID row per editor and period). Only such clashing rows get a "Period 0/0" of their own;
--    - every other (workspace, month, year) found in "Payroll", "MonthlyBonus", "MonthlyRank" or "PayrollLock" gets an extra
--      legacy period of its own (rows of another month), so V81 can link every row; those carry no tasks and are created one
--      second (two, three... newest month first) before the workspace's own period, so the own period stays "the newest";
--    - status LOCKED when the period's rows hold a "PayrollLock" with "isLocked", or any PAID "Payroll" row (payments are
--      only recorded in a LOCKED/CLOSED period); else OPEN. "lockedAt" = the lock's time, else the last payment's, else now;
--    - where each legacy "Payroll"/"MonthlyBonus"/"MonthlyRank" row goes is decided HERE, once, and kept in the helper table
--      "PayrollPeriodLegacyLink" that V81 reads and drops (so V80 and V81 can never disagree).
--
-- Ids of legacy periods are deterministic (md5 of workspace + cycle, uuid-formatted), so the read-only preview
-- (QA-OUTPUT/fix-evidence/ka-preview.sql) and any re-run on a copy name the same rows.
--
-- Lock footprint: one transaction. ALTER TABLE "Task" takes ACCESS EXCLUSIVE until commit; under it: a metadata-only ADD
-- COLUMN, one set-based UPDATE of every task (no version bump: the period is not an edit a pending CAS should lose to), the
-- FK validation scan and one index build. The V51 touch trigger is held off for the backfill only, as V72 did, so no
-- task's "updatedAt" moves.

CREATE TABLE "PayrollPeriod" (
    id            text                           NOT NULL PRIMARY KEY,
    "workspaceId" text                           NOT NULL
        CONSTRAINT "PayrollPeriod_workspaceId_fkey" REFERENCES "Workspace" (id) ON UPDATE CASCADE ON DELETE RESTRICT,
    "profileId"   text
        CONSTRAINT "PayrollPeriod_profileId_fkey" REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE SET NULL,
    name          text                           NOT NULL
        CONSTRAINT "PayrollPeriod_name_check" CHECK (btrim(name) <> ''),
    status        text                           NOT NULL DEFAULT 'OPEN'
        CONSTRAINT "PayrollPeriod_status_check" CHECK (status IN ('OPEN', 'LOCKED', 'CLOSED')),
    "openedAt"    timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "openedById"  text,
    "lockedAt"    timestamp(3) without time zone,
    "lockedById"  text,
    "closedAt"    timestamp(3) without time zone,
    "closedById"  text,
    "legacyMonth" integer,
    "legacyYear"  integer,
    version       integer                        NOT NULL DEFAULT 0,
    "createdAt"   timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- LOCKED and CLOSED both went through a lock; CLOSED also says when.
    CONSTRAINT "PayrollPeriod_locked_stamp_check" CHECK (status = 'OPEN' OR "lockedAt" IS NOT NULL),
    CONSTRAINT "PayrollPeriod_closed_stamp_check" CHECK (status <> 'CLOSED' OR "closedAt" IS NOT NULL),
    CONSTRAINT "PayrollPeriod_legacy_pair_check" CHECK (("legacyMonth" IS NULL) = ("legacyYear" IS NULL))
);

-- The name is a label (1606 PAYROLL_PERIOD_NAME_TAKEN): unique per workspace, case-insensitively.
CREATE UNIQUE INDEX "PayrollPeriod_workspaceId_name_key" ON "PayrollPeriod" USING btree ("workspaceId", lower(name));
-- At most one legacy period per old cycle of a workspace (V81 links rows by it).
CREATE UNIQUE INDEX "PayrollPeriod_workspaceId_legacy_key" ON "PayrollPeriod" USING btree ("workspaceId", "legacyYear", "legacyMonth")
    WHERE "legacyMonth" IS NOT NULL;
-- "Newest open" / "newest locked or closed" of a workspace.
CREATE INDEX "PayrollPeriod_workspaceId_status_createdAt_idx" ON "PayrollPeriod" USING btree ("workspaceId", status, "createdAt");

-- a) Each workspace's own cycle (m, y; both NULL = none -> "Period 1"). Temporary: gone when this migration commits.
CREATE TEMPORARY TABLE v80_own_cycle ON COMMIT DROP AS
WITH named AS (
    SELECT w.id                                                  AS ws,
           w."profileId"                                         AS profile,
           w."cycleMonth"                                        AS cm,
           w."cycleYear"                                         AS cy,
           regexp_match(w.name, '(\d{1,2})\s*/\s*(\d{4})')       AS nm
      FROM "Workspace" w
),
row_keys AS (
    SELECT "workspaceId" AS ws, month AS m, year AS y FROM "Payroll"
    UNION
    SELECT "workspaceId", month, year FROM "MonthlyBonus"
    UNION
    SELECT "workspaceId", month, year FROM "MonthlyRank"
    UNION
    SELECT "workspaceId", month, year FROM "PayrollLock"
),
single_key AS (
    -- the workspace's legacy rows, 0/0 aside, all carry ONE (month, year)
    SELECT ws, min(m) AS m, min(y) AS y
      FROM row_keys
     WHERE NOT (m = 0 AND y = 0)
     GROUP BY ws
    HAVING count(*) = 1
)
SELECT n.ws,
       n.profile,
       CASE WHEN n.cm IS NOT NULL AND n.cy IS NOT NULL THEN n.cm
            WHEN n.nm[1]::int BETWEEN 1 AND 12 AND n.nm[2]::int BETWEEN 2020 AND 2099 THEN n.nm[1]::int
            ELSE s.m END AS m,
       CASE WHEN n.cm IS NOT NULL AND n.cy IS NOT NULL THEN n.cy
            WHEN n.nm[1]::int BETWEEN 1 AND 12 AND n.nm[2]::int BETWEEN 2020 AND 2099 THEN n.nm[2]::int
            ELSE s.y END AS y
  FROM named n
  LEFT JOIN single_key s ON s.ws = n.ws;

-- b) Every legacy pay row and lock row of a workspace, and whether it belongs to the workspace's own period ("to_own").
CREATE TEMPORARY TABLE v80_legacy_row ON COMMIT DROP AS
WITH raw AS (
    SELECT 'Payroll'::text AS tbl, r.id, r."workspaceId" AS ws, r."userId" AS uid, r.month AS m, r.year AS y,
           r.status = 'PAID' AS paid, r."paidAt" AS paid_at, false AS locked,
           NULL::timestamp(3) without time zone AS lock_at, NULL::text AS lock_by
      FROM "Payroll" r
    UNION ALL
    SELECT 'MonthlyBonus', b.id, b."workspaceId", b."userId", b.month, b.year, false, NULL, false, NULL, NULL
      FROM "MonthlyBonus" b
    UNION ALL
    SELECT 'MonthlyRank', k.id, k."workspaceId", k."userId", k.month, k.year, false, NULL, false, NULL, NULL
      FROM "MonthlyRank" k
    UNION ALL
    SELECT 'PayrollLock', l.id, l."workspaceId", NULL, l.month, l.year, false, NULL, l."isLocked", l."lockedAt", l."lockedBy"
      FROM "PayrollLock" l
)
SELECT raw.*,
       CASE
           WHEN raw.m = o.m AND raw.y = o.y THEN true
           -- 0/0 = the own cycle, unless the editor already has a row of that table there (then "Period 0/0").
           WHEN raw.m = 0 AND raw.y = 0 THEN NOT (
                   (raw.tbl = 'Payroll' AND raw.paid
                       AND EXISTS (SELECT 1 FROM "Payroll" x
                                    WHERE x."workspaceId" = raw.ws AND x."userId" = raw.uid
                                      AND x.month = o.m AND x.year = o.y AND x.status = 'PAID'))
                OR (raw.tbl = 'MonthlyBonus'
                       AND EXISTS (SELECT 1 FROM "MonthlyBonus" x
                                    WHERE x."workspaceId" = raw.ws AND x."userId" = raw.uid
                                      AND x.month = o.m AND x.year = o.y))
                OR (raw.tbl = 'MonthlyRank'
                       AND EXISTS (SELECT 1 FROM "MonthlyRank" x
                                    WHERE x."workspaceId" = raw.ws AND x."userId" = raw.uid
                                      AND x.month = o.m AND x.year = o.y)))
           ELSE false
       END AS to_own
  FROM raw
  JOIN v80_own_cycle o ON o.ws = raw.ws;

-- c) Every legacy period: one own period per workspace (rn 0) plus one per other (workspace, month, year) of its rows.
INSERT INTO "PayrollPeriod" (id, "workspaceId", "profileId", name, status, "openedAt", "lockedAt", "lockedById",
                             "legacyMonth", "legacyYear", version, "createdAt", "updatedAt")
WITH own_facts AS (
    SELECT o.ws, o.profile, o.m, o.y, 0::bigint AS rn,
           COALESCE(bool_or(r.locked), false)            AS is_locked,
           max(r.lock_at) FILTER (WHERE r.locked)        AS lock_at,
           max(r.lock_by) FILTER (WHERE r.locked)        AS lock_by,
           COALESCE(bool_or(r.paid), false)              AS has_paid,
           max(r.paid_at) FILTER (WHERE r.paid)          AS paid_at
      FROM v80_own_cycle o
      LEFT JOIN v80_legacy_row r ON r.ws = o.ws AND r.to_own
     GROUP BY o.ws, o.profile, o.m, o.y
),
extra_facts AS (
    SELECT r.ws, o.profile, r.m, r.y,
           row_number() OVER (PARTITION BY r.ws ORDER BY r.y DESC, r.m DESC) AS rn,
           bool_or(r.locked)                             AS is_locked,
           max(r.lock_at) FILTER (WHERE r.locked)        AS lock_at,
           max(r.lock_by) FILTER (WHERE r.locked)        AS lock_by,
           bool_or(r.paid)                               AS has_paid,
           max(r.paid_at) FILTER (WHERE r.paid)          AS paid_at
      FROM v80_legacy_row r
      JOIN v80_own_cycle o ON o.ws = r.ws
     WHERE NOT r.to_own
     GROUP BY r.ws, o.profile, r.m, r.y
),
facts AS (
    SELECT * FROM own_facts
    UNION ALL
    SELECT * FROM extra_facts
)
SELECT md5('PayrollPeriod:' || f.ws || ':' || COALESCE(f.y::text, '-') || ':' || COALESCE(f.m::text, '-'))::uuid::text,
       f.ws,
       f.profile,
       CASE
           WHEN f.m IS NULL THEN 'Period 1'
           WHEN f.m BETWEEN 1 AND 12 THEN (ARRAY ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August',
                                                   'September', 'October', 'November', 'December'])[f.m] || ' ' || f.y
           ELSE 'Period ' || f.m || '/' || f.y
       END,
       CASE WHEN f.is_locked OR f.has_paid THEN 'LOCKED' ELSE 'OPEN' END,
       localtimestamp,
       CASE WHEN f.is_locked OR f.has_paid THEN COALESCE(f.lock_at, f.paid_at, localtimestamp) END,
       CASE WHEN f.is_locked OR f.has_paid THEN f.lock_by END,
       f.m,
       f.y,
       0,
       localtimestamp - make_interval(secs => f.rn),
       localtimestamp
  FROM facts f;

-- d) Where each legacy Payroll / MonthlyBonus / MonthlyRank row goes — read and dropped by V81.
CREATE TABLE "PayrollPeriodLegacyLink" (
    tbl               text NOT NULL,
    "rowId"           text NOT NULL,
    "payrollPeriodId" text NOT NULL,
    PRIMARY KEY (tbl, "rowId")
);

INSERT INTO "PayrollPeriodLegacyLink" (tbl, "rowId", "payrollPeriodId")
SELECT r.tbl,
       r.id,
       md5('PayrollPeriod:' || r.ws || ':'
           || CASE WHEN r.to_own THEN COALESCE(o.y::text, '-') || ':' || COALESCE(o.m::text, '-')
                   ELSE r.y::text || ':' || r.m::text END)::uuid::text
  FROM v80_legacy_row r
  JOIN v80_own_cycle o ON o.ws = r.ws
 WHERE r.tbl <> 'PayrollLock';

ALTER TABLE "Task" ADD COLUMN "payrollPeriodId" text;

-- e) Every task of a workspace, archived and cancelled ones included, into the workspace's own period. A task without a
--    workspace (none expected) keeps NULL and shows in "Tasks without a period".
ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";

UPDATE "Task" t
   SET "payrollPeriodId" = md5('PayrollPeriod:' || o.ws || ':' || COALESCE(o.y::text, '-') || ':'
                               || COALESCE(o.m::text, '-'))::uuid::text
  FROM v80_own_cycle o
 WHERE o.ws = t."workspaceId";

ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";

ALTER TABLE "Task"
    ADD CONSTRAINT "Task_payrollPeriodId_fkey" FOREIGN KEY ("payrollPeriodId") REFERENCES "PayrollPeriod" (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

CREATE INDEX "Task_workspaceId_payrollPeriodId_idx" ON "Task" USING btree ("workspaceId", "payrollPeriodId");

-- Rollback. The supported way back is the database backup taken right before deploying V80-V83 (plan §8.1), restored
-- together with the previous API build. A manual undo is only safe BEFORE the new app has written anything: once it has,
-- V81's dropped keys cannot come back as they were — a Revert then Record in a legacy period leaves two "Payroll" rows of
-- one (userId, month, year, workspaceId) (REVERTED + PAID), periods made by the app write rows with NULL month/year, and
-- "BonusConfig" (kept untouched) no longer follows the tier edits. Manual undo before any app write, V83 -> V80 in reverse
-- order; for this file: DROP INDEX "Task_workspaceId_payrollPeriodId_idx"; ALTER TABLE "Task" DROP CONSTRAINT
-- "Task_payrollPeriodId_fkey"; ALTER TABLE "Task" DROP COLUMN "payrollPeriodId"; DROP TABLE "PayrollPeriod";
