-- QA VQ-16 (legacy catalogue [ADD-11]) — the Manager picked when a task is created, as its own column.
--
-- "managerId" is the person the creator chose to be responsible for the task (an OWNER/ADMIN of its workspace when it was
-- chosen). It is NOT "assignedById": that one is the ASSIGNER — set when a task is created with an editor, rewritten by
-- assign, cleared by claim, return and unassign (TaskRepository CAS queries) — so it could never hold an explicit choice.
-- No CAS of the assignment family writes "managerId"; it changes only through create and the admin task update.
-- "The manager" of a task (TaskManagerResolver, spec v2 §3) is "managerId" while still an active member of the task's
-- workspace, then "assignedById" under the same test, else every active OWNER/ADMIN.
--
-- Declared like "assignedById" (V1 baseline): text, FK to "User" ON UPDATE CASCADE ON DELETE SET NULL (a deleted user is
-- no one's manager — the resolver then falls back), and a btree index (the FK's ON DELETE needs it, as for "assignedById").
--
-- Lock footprint: Flyway runs this file in one transaction, so the ACCESS EXCLUSIVE lock the first ALTER takes on "Task" is
-- held until it commits. Everything under it is short: the column is nullable with no default (metadata only — no table
-- rewrite, no backfill; existing tasks keep NULL and resolve exactly as before), the FK check reads a column that is NULL
-- on every row, and the index build is one pass over "Task" (well under a second at today's size).
ALTER TABLE "Task" ADD COLUMN "managerId" text;

ALTER TABLE "Task"
    ADD CONSTRAINT "Task_managerId_fkey" FOREIGN KEY ("managerId") REFERENCES "User" (id)
        ON UPDATE CASCADE ON DELETE SET NULL;

CREATE INDEX "Task_managerId_idx" ON "Task" USING btree ("managerId");

-- Rollback (manual, nothing reads the column but the app): DROP INDEX "Task_managerId_idx";
-- ALTER TABLE "Task" DROP CONSTRAINT "Task_managerId_fkey"; ALTER TABLE "Task" DROP COLUMN "managerId";
