-- Payroll period, round B (QA-OUTPUT/KE-HOACH-KY-LUONG.md §2.5, §4.2 row "Invoice", §4.6). V84 stays unused: round A2
-- needed no migration, and a version gap is fine for Flyway.
--
-- "Invoice"."payrollPeriodId" — the payroll period an invoice bills (owner decision 1 of 2026-10-12: a task's client
-- invoice and its editor's pay go by the same period). text, NULL = an invoice without a period. FK to "PayrollPeriod",
-- ON DELETE RESTRICT:
--   - a period an invoice names cannot be deleted. The period delete answers 1609 PAYROLL_PERIOD_NOT_EMPTY: it already maps
--     any FK violation of its RESTRICT children to that code;
--   - on a workspace hard delete, FinanceWorkspaceEventListener (ordered first) removes the workspace's invoices before
--     PayrollWorkspaceEventListener removes its periods.
-- Index ("workspaceId", "payrollPeriodId") serves the invoice list filter (GET /workspaces/{ws}/finance/invoices?periodId=).
-- The app writes the column once, when it creates the invoice (InvoiceServiceImpl.createInvoiceRecord). The entity maps it
-- updatable = false.
--
-- Backfill of the existing invoices: one set-based statement. An invoice gets a period only when ALL its linked tasks carry
-- the SAME non-null "payrollPeriodId", and that period belongs to the invoice's own workspace. Everything else stays NULL:
-- tasks in several periods, a linked task without a period, no linked task at all, an invoice without a workspace, tasks of
-- another workspace.
-- "Linked tasks" = the tasks its lines name ("InvoiceItem"."taskId") plus the tasks it claimed ("Task"."invoiceId"). A VOID
-- invoice released its tasks ("Task"."invoiceId" cleared), but its lines still name them. Lines without a task do not count
-- either way: free lines, and lines whose task was hard-deleted since ("InvoiceItem_taskId_fkey" is ON DELETE SET NULL).
-- Right after V80 every task of a workspace sits in that workspace's own legacy period. So in practice an invoice is stamped
-- with its workspace's legacy period when all its tasks belong to that workspace.
--
-- Lock footprint: one transaction.
--   - "Invoice": ACCESS EXCLUSIVE until commit, for a metadata-only ADD COLUMN, one UPDATE of the stamped rows, the FK
--     validation scan and one index build. All of them run over "Invoice", which is small next to "Task".
--   - "Task" and "InvoiceItem" are only read: one sequential scan each, hash-aggregated. No index on "Task"."invoiceId" is
--     needed or added.
--   - "PayrollPeriod": SHARE ROW EXCLUSIVE until commit (ADD FOREIGN KEY locks the referenced table). Period create /
--     rename / Lock / Close / delete wait for V85 to commit; run it with the app stopped, as planned (plan §8).
--   - "Invoice" has no touch trigger, so "updatedAt" is left as it was (like V79's backfill).
-- Read-only preview of this backfill: section 10 of QA-OUTPUT/fix-evidence/ka-preview.sql (counts only).

ALTER TABLE "Invoice" ADD COLUMN "payrollPeriodId" text;

WITH linked AS (
    SELECT it."invoiceId" AS invoice_id, it."taskId" AS task_id
      FROM "InvoiceItem" it
     WHERE it."taskId" IS NOT NULL
    UNION
    SELECT t."invoiceId", t.id
      FROM "Task" t
     WHERE t."invoiceId" IS NOT NULL),
per_invoice AS (
    SELECT l.invoice_id, min(t."payrollPeriodId") AS period_id
      FROM linked l
      JOIN "Task" t ON t.id = l.task_id
     GROUP BY l.invoice_id
    HAVING count(*) = count(t."payrollPeriodId")                 -- no linked task without a period
       AND min(t."payrollPeriodId") = max(t."payrollPeriodId"))  -- and one single period among them
UPDATE "Invoice" i
   SET "payrollPeriodId" = p.period_id
  FROM per_invoice p
  JOIN "PayrollPeriod" pp ON pp.id = p.period_id
 WHERE i.id = p.invoice_id
   AND pp."workspaceId" = i."workspaceId";

ALTER TABLE "Invoice"
    ADD CONSTRAINT "Invoice_payrollPeriodId_fkey" FOREIGN KEY ("payrollPeriodId") REFERENCES "PayrollPeriod" (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

CREATE INDEX "Invoice_workspaceId_payrollPeriodId_idx" ON "Invoice" USING btree ("workspaceId", "payrollPeriodId");

-- Rollback. The supported way back is the database backup taken right before the deploy (plan §8.1), restored together with
-- the previous API build. A manual undo of this file alone loses only the invoice -> period labels:
-- DROP INDEX "Invoice_workspaceId_payrollPeriodId_idx"; ALTER TABLE "Invoice" DROP CONSTRAINT "Invoice_payrollPeriodId_fkey";
-- ALTER TABLE "Invoice" DROP COLUMN "payrollPeriodId"; DELETE FROM flyway_schema_history WHERE version = '85';
