-- Payroll period, round A (KE-HOACH-KY-LUONG.md §2.3, §3.5, §4.2, §5): the snapshot a Lock takes, one row per paid task.
--
-- "PayrollPeriodItem" — kind TASK: one completed task as it stood at Lock (pay, editor, folder path, completion time);
-- kind ADJUSTMENT: an amount an admin adds to an OPEN period with a reason (optionally against a "sourceItemId" of an
-- earlier period, to make up a change found after that period locked). The Salary page, the payment's computed base and
-- the "Changes after lock" list read these rows, never the live tasks, once a period is LOCKED/CLOSED.
--
-- Guards:
-- - partial UNIQUE ("taskId") WHERE kind = 'TASK': a task is paid in ONE period, whatever moves it (§5 first row) — even a
--   period change made by hand in SQL cannot pay it twice;
-- - partial UNIQUE ("sourceItemId") WHERE kind = 'ADJUSTMENT': one make-up per source item (§5 H4). The FK on
--   "sourceItemId" (NO ACTION) also refuses to delete an item another period's adjustment points at — i.e. the source
--   period cannot be unlocked under it;
-- - "taskId" has NO foreign key: a deleted task stays in the paid history (and shows as "task deleted" in the
--   discrepancies);
-- - "workspaceId" (not in the plan's column list, added on purpose): the rows are tenant data — the column makes them a
--   WorkspaceScopedEntity under WorkspaceScopedRepositoryTest, and lets a hard-deleted workspace's rows go in one statement.
--
-- Legacy LOCKED periods (V80) never had a snapshot — the old Lock only wrote bonuses. Their snapshot is rebuilt here from
-- each task's CURRENT figures, flagged "reconstructed" (§3.5): every task of the period in "Hoàn tất" with an editor —
-- archived ones included, exactly the set the old payroll page summed —, with its client (Brand, or Project under its
-- Brand) and Sub-folder names as they are now. Deterministic ids (md5 of the task id).
-- Cut-off at the payment: an editor who already has a PAID row in the period was paid for the work completed by then, so
-- only their tasks completed at or before that row's "paidAt" go in (a task without "completedAt" counts as before). A
-- task they completed after it (the next month's work, carried on in the same workspace) stays out of the snapshot; the
-- period's Close then moves it to an OPEN period, where it is paid (Close moves every task the snapshot does not hold).
-- An editor without a PAID row gets every completed task. Then each "MonthlyRank" row of those periods gets "baseVnd" (the
-- editor's snapshot total, 0 when the row is penalty-only) and "payoutCurrency" (the member's chosen currency in that
-- workspace; no row means dong, as V65 defined).
--
-- "sourceItemId" also gets a plain (non-unique) index: the FK's referential check on every deleted item (Unlock, an
-- adjustment's delete, a workspace hard delete) looks rows up by "sourceItemId" alone, which the partial unique index
-- (it carries a kind predicate) cannot serve — without it each deleted item costs a scan of the whole table.

CREATE TABLE "PayrollPeriodItem" (
    id                  text                           NOT NULL PRIMARY KEY,
    "payrollPeriodId"   text                           NOT NULL
        CONSTRAINT "PayrollPeriodItem_payrollPeriodId_fkey" REFERENCES "PayrollPeriod" (id) ON UPDATE CASCADE ON DELETE RESTRICT,
    "workspaceId"       text                           NOT NULL
        CONSTRAINT "PayrollPeriodItem_workspaceId_fkey" REFERENCES "Workspace" (id) ON UPDATE CASCADE ON DELETE RESTRICT,
    kind                text                           NOT NULL
        CONSTRAINT "PayrollPeriodItem_kind_check" CHECK (kind IN ('TASK', 'ADJUSTMENT')),
    "taskId"            text,
    "assigneeId"        text                           NOT NULL,
    "valueVnd"          numeric(65, 30)                NOT NULL,
    "editorCurrency"    text
        CONSTRAINT "PayrollPeriodItem_editorCurrency_check"
            CHECK ("editorCurrency" IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    "editorAmount"      numeric(65, 30),
    title               text,
    "clientId"          integer,
    "clientName"        text,
    "brandName"         text,
    "projectName"       text,
    "projectFolderId"   text,
    "projectFolderName" text,
    "completedAt"       timestamp(3) without time zone,
    reconstructed       boolean                        NOT NULL DEFAULT false,
    reason              text,
    "sourceItemId"      text
        CONSTRAINT "PayrollPeriodItem_sourceItemId_fkey" REFERENCES "PayrollPeriodItem" (id) ON UPDATE CASCADE,
    "createdById"       text,
    "createdAt"         timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "PayrollPeriodItem_task_check" CHECK (kind <> 'TASK' OR "taskId" IS NOT NULL),
    CONSTRAINT "PayrollPeriodItem_adjustment_reason_check"
        CHECK (kind <> 'ADJUSTMENT' OR (reason IS NOT NULL AND btrim(reason) <> '')),
    CONSTRAINT "PayrollPeriodItem_source_check" CHECK (kind = 'ADJUSTMENT' OR "sourceItemId" IS NULL)
);

CREATE UNIQUE INDEX "PayrollPeriodItem_taskId_task_key" ON "PayrollPeriodItem" USING btree ("taskId") WHERE kind = 'TASK';
CREATE UNIQUE INDEX "PayrollPeriodItem_sourceItemId_adjustment_key" ON "PayrollPeriodItem" USING btree ("sourceItemId")
    WHERE kind = 'ADJUSTMENT' AND "sourceItemId" IS NOT NULL;
CREATE INDEX "PayrollPeriodItem_payrollPeriodId_assigneeId_idx" ON "PayrollPeriodItem" USING btree ("payrollPeriodId", "assigneeId");
CREATE INDEX "PayrollPeriodItem_workspaceId_idx" ON "PayrollPeriodItem" USING btree ("workspaceId");
CREATE INDEX "PayrollPeriodItem_sourceItemId_idx" ON "PayrollPeriodItem" USING btree ("sourceItemId")
    WHERE "sourceItemId" IS NOT NULL;

INSERT INTO "PayrollPeriodItem" (id, "payrollPeriodId", "workspaceId", kind, "taskId", "assigneeId", "valueVnd",
                                 "editorCurrency", "editorAmount", title, "clientId", "clientName", "brandName",
                                 "projectName", "projectFolderId", "projectFolderName", "completedAt", reconstructed,
                                 "createdAt")
SELECT md5('PayrollPeriodItem:TASK:' || t.id)::uuid::text,
       p.id,
       p."workspaceId",
       'TASK',
       t.id,
       t."assigneeId",
       t.value,
       t."editorCurrency",
       t."editorAmount",
       t.title,
       t."clientId",
       c.name,
       COALESCE(brand.name, c.name),
       CASE WHEN c."parentId" IS NOT NULL THEN c.name END,
       t."projectFolderId",
       f.name,
       t."completedAt",
       true,
       localtimestamp
  FROM "PayrollPeriod" p
  JOIN "Task" t ON t."payrollPeriodId" = p.id AND t."workspaceId" = p."workspaceId"
  LEFT JOIN "Client" c ON c.id = t."clientId"
  LEFT JOIN "Client" brand ON brand.id = c."parentId"
  LEFT JOIN "ProjectFolder" f ON f.id = t."projectFolderId"
  LEFT JOIN LATERAL (SELECT max(r."paidAt") AS paid_at
                       FROM "Payroll" r
                      WHERE r."payrollPeriodId" = p.id AND r."userId" = t."assigneeId" AND r.status = 'PAID') pay ON true
 WHERE p.status = 'LOCKED'
   AND t.status = 'Hoàn tất'
   AND t."assigneeId" IS NOT NULL
   AND (pay.paid_at IS NULL OR t."completedAt" IS NULL OR t."completedAt" <= pay.paid_at);

UPDATE "MonthlyRank" k
   SET "baseVnd"        = COALESCE((SELECT sum(i."valueVnd") FROM "PayrollPeriodItem" i
                                     WHERE i."payrollPeriodId" = k."payrollPeriodId" AND i."assigneeId" = k."userId"
                                       AND i.kind = 'TASK'), 0),
       "payoutCurrency" = COALESCE((SELECT pc.currency FROM "PayoutCurrency" pc
                                     WHERE pc."workspaceId" = k."workspaceId" AND pc."userId" = k."userId"), 'VND')
  FROM "PayrollPeriod" p
 WHERE p.id = k."payrollPeriodId"
   AND p.status = 'LOCKED';
