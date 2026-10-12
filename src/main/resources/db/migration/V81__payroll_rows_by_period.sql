-- Payroll period, round A (KE-HOACH-KY-LUONG.md §4.2, §4.5, §5 H5): "Payroll", "MonthlyBonus" and "MonthlyRank" are keyed
-- by period instead of (user, month, year, workspace).
--
-- 1) "payrollPeriodId" on the three tables (text, FK ON DELETE RESTRICT — a period with pay rows cannot be deleted),
--    linked for every legacy row as V80 decided ("PayrollPeriodLegacyLink": by (workspaceId, month, year), the 0/0 rows
--    to the workspace's own period unless they clash there), then the helper table is dropped. V80 made a period for
--    EVERY row it linked, so no row is left without one.
-- 2) The four old unique keys of V1 go (they made a second period, or a reverted-then-repaid row, impossible):
--    Payroll/MonthlyBonus/MonthlyRank (userId, month, year, workspaceId) and PayrollLock (month, year, workspaceId).
--    New keys: one PAID "Payroll" row per (period, user) — REVERTED rows stay beside it (Q5=A) —, one "MonthlyBonus" and
--    one "MonthlyRank" row per (period, user). NULL periods never collide.
-- 3) "month"/"year" become NULL-able on the three tables: legacy rows keep them, rows of app-made periods have none.
-- 4) "Payroll": "computedBase" (the server's base, Q1=B — NULL on legacy rows, which predate it), "baseOverrideReason"
--    (required whenever the recorded base differs from the computed one — 1607, also checked here), and the revert trail
--    "revertedAt"/"revertedById"/"revertReason" with the new status REVERTED (a revert no longer deletes the row).
--    "status" was a free text column; it gets a CHECK (UNPAID, PAID, REVERTED) — validated when every existing row already
--    complies, otherwise added NOT VALID with a WARNING (new writes are still checked; nothing is rewritten).
-- 5) "MonthlyRank" becomes the per-editor summary taken at Lock: + "baseVnd" (sum of the editor's completed task pay in
--    the snapshot) and "payoutCurrency" (filled for legacy LOCKED periods by V82).
--
-- Small tables (one row per editor and month); the ALTERs are metadata-only, the UPDATEs one pass each.

ALTER TABLE "Payroll"
    ADD COLUMN "payrollPeriodId"    text,
    ADD COLUMN "computedBase"       numeric(65, 30),
    ADD COLUMN "baseOverrideReason" text,
    ADD COLUMN "revertedAt"         timestamp(3) without time zone,
    ADD COLUMN "revertedById"       text,
    ADD COLUMN "revertReason"       text,
    ALTER COLUMN month DROP NOT NULL,
    ALTER COLUMN year DROP NOT NULL;

ALTER TABLE "MonthlyBonus"
    ADD COLUMN "payrollPeriodId" text,
    ALTER COLUMN month DROP NOT NULL,
    ALTER COLUMN year DROP NOT NULL;

ALTER TABLE "MonthlyRank"
    ADD COLUMN "payrollPeriodId" text,
    ADD COLUMN "baseVnd"         numeric(65, 30),
    ADD COLUMN "payoutCurrency"  text
        CONSTRAINT "MonthlyRank_payoutCurrency_check"
            CHECK ("payoutCurrency" IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    ALTER COLUMN month DROP NOT NULL,
    ALTER COLUMN year DROP NOT NULL;

UPDATE "Payroll" r
   SET "payrollPeriodId" = l."payrollPeriodId"
  FROM "PayrollPeriodLegacyLink" l
 WHERE l.tbl = 'Payroll' AND l."rowId" = r.id;

UPDATE "MonthlyBonus" b
   SET "payrollPeriodId" = l."payrollPeriodId"
  FROM "PayrollPeriodLegacyLink" l
 WHERE l.tbl = 'MonthlyBonus' AND l."rowId" = b.id;

UPDATE "MonthlyRank" k
   SET "payrollPeriodId" = l."payrollPeriodId"
  FROM "PayrollPeriodLegacyLink" l
 WHERE l.tbl = 'MonthlyRank' AND l."rowId" = k.id;

DROP TABLE "PayrollPeriodLegacyLink";

DROP INDEX IF EXISTS "Payroll_userId_month_year_workspaceId_key";
DROP INDEX IF EXISTS "MonthlyBonus_userId_month_year_workspaceId_key";
DROP INDEX IF EXISTS "MonthlyRank_userId_month_year_workspaceId_key";
DROP INDEX IF EXISTS "PayrollLock_month_year_workspaceId_key";

ALTER TABLE "Payroll"
    ADD CONSTRAINT "Payroll_payrollPeriodId_fkey" FOREIGN KEY ("payrollPeriodId") REFERENCES "PayrollPeriod" (id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    ADD CONSTRAINT "Payroll_reverted_stamp_check" CHECK (status <> 'REVERTED' OR "revertedAt" IS NOT NULL),
    ADD CONSTRAINT "Payroll_base_override_reason_check"
        CHECK ("computedBase" IS NULL OR "baseSalary" = "computedBase"
               OR ("baseOverrideReason" IS NOT NULL AND btrim("baseOverrideReason") <> ''));

ALTER TABLE "MonthlyBonus"
    ADD CONSTRAINT "MonthlyBonus_payrollPeriodId_fkey" FOREIGN KEY ("payrollPeriodId") REFERENCES "PayrollPeriod" (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

ALTER TABLE "MonthlyRank"
    ADD CONSTRAINT "MonthlyRank_payrollPeriodId_fkey" FOREIGN KEY ("payrollPeriodId") REFERENCES "PayrollPeriod" (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

-- One PAID row per editor and period (two tabs recording the same payment: one wins, 1594 / same row for the other).
CREATE UNIQUE INDEX "Payroll_payrollPeriodId_userId_paid_key" ON "Payroll" USING btree ("payrollPeriodId", "userId")
    WHERE status = 'PAID';
-- Every row of an editor in a period, REVERTED ones included (history, FK checks).
CREATE INDEX "Payroll_payrollPeriodId_userId_idx" ON "Payroll" USING btree ("payrollPeriodId", "userId");
CREATE UNIQUE INDEX "MonthlyBonus_payrollPeriodId_userId_key" ON "MonthlyBonus" USING btree ("payrollPeriodId", "userId");
CREATE UNIQUE INDEX "MonthlyRank_payrollPeriodId_userId_key" ON "MonthlyRank" USING btree ("payrollPeriodId", "userId");

DO $$
DECLARE
    unknown_statuses integer;
BEGIN
    SELECT count(*) INTO unknown_statuses FROM "Payroll" WHERE status NOT IN ('UNPAID', 'PAID', 'REVERTED');
    IF unknown_statuses = 0 THEN
        ALTER TABLE "Payroll" ADD CONSTRAINT "Payroll_status_check" CHECK (status IN ('UNPAID', 'PAID', 'REVERTED'));
    ELSE
        ALTER TABLE "Payroll" ADD CONSTRAINT "Payroll_status_check" CHECK (status IN ('UNPAID', 'PAID', 'REVERTED')) NOT VALID;
        RAISE WARNING 'V81: % "Payroll" row(s) carry a status other than UNPAID/PAID/REVERTED; "Payroll_status_check" was added NOT VALID (existing rows untouched, new writes checked).', unknown_statuses;
    END IF;
END $$;
