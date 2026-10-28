-- UX core-flow round, backend gaps B2 + B4r (owner decision D8, PLAN §9.2). Additive only: one new table, three new
-- nullable Task columns, one back-fill. Nothing existing is changed, renamed or dropped; "Task"."clientFeedback" stays and
-- is still written by the portal (compatibility).
--
-- B2 · "TaskClientNote": every "Request changes" note a client writes in the client portal, one row per time the note is
-- saved, with the version the client was looking at and the date. Before this the only copy was "Task"."clientFeedback",
-- overwritten by the next note and unreadable once a new version was uploaded. Owned and written by the `review` module
-- (review/package-info.java); the portal writes through review's port `ClientNoteRecorder`. Read by staff only
-- (GET /api/v1/tasks/{taskId}/client-notes, the task read guard); never sent to the portal or to /r/ guests.
--   source         'PORTAL' only for now (the CHECK lists every allowed value; a new source widens it in its own migration)
--   authorLabel    the portal link's client name at the time (a snapshot: it survives a rename or delete of the client)
--   assetId, versionId, versionNumber   the deliverable the portal showed the client for this task when they wrote the
--                  note (the same lookup that fills the portal card); all three null when it showed none (a link-only task)
--                  and on back-filled rows. Plain ids, no FK: the note must outlive a trashed or purged version.
--
-- B4r · "Task"."submitNote" / "submitNoteAt" / "submitNoteById": the note typed with the guided Submit (or the editor's
-- own delivery move), when, and by whom. A Submit without a note clears all three, so an old note never reads as current.
--
-- Back-fill: one PORTAL row per task that already has a non-blank "clientFeedback" AND a "clientReviewedAt" (the note's
-- best known date), version unknown (null). Its id is 'backfill-' || task id, so running this file again inserts nothing
-- twice (ON CONFLICT DO NOTHING). A task whose note has no review time is not back-filled; its note stays readable on
-- "Task"."clientFeedback" as before. Both labels are approximate for old rows: today only the portal writes
-- "clientFeedback", but rows from the baseline or the legacy import cannot be told apart, so they are labelled PORTAL
-- too; and a note saved on a closed task keeps the older review time ("clientReviewedAt" is not moved then), so its
-- date can be earlier than the note.
--
-- Idempotent: IF NOT EXISTS on every object, ON CONFLICT DO NOTHING on the back-fill.
--
-- Locks (BE-REVIEW): Flyway runs this file as one transaction, so every lock is held until it commits. The order keeps
-- the strong lock short: the new table and the back-fill first (the foreign key takes SHARE ROW EXCLUSIVE on "Task":
-- Task reads go on, writes wait), the three ALTER TABLE "Task" last (ACCESS EXCLUSIVE, metadata-only: nullable columns
-- without a default), right before the commit. lock_timeout bounds the wait for each lock: if a long query holds "Task",
-- the migration fails and rolls back whole (transactional DDL) instead of queueing every Task query behind it, and the
-- next start applies it again. SET LOCAL ends with this transaction.
--
-- Rollback (manual; take a pg_dump first, PLAN §9.4 — restoring that dump is the full rollback). By hand, losing only the
-- client-note history and the submit notes written since this migration:
--   DROP TABLE IF EXISTS "TaskClientNote";
--   ALTER TABLE "Task" DROP COLUMN IF EXISTS "submitNote", DROP COLUMN IF EXISTS "submitNoteAt",
--                      DROP COLUMN IF EXISTS "submitNoteById";
--   DELETE FROM flyway_schema_history WHERE version = '101';
-- and deploy an API build from before this migration (its entities do not map these columns).

SET LOCAL lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS "TaskClientNote" (
    id              text PRIMARY KEY,
    "taskId"        text NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    "workspaceId"   text NOT NULL,
    source          text NOT NULL,
    body            text NOT NULL,
    "authorLabel"   text,
    "assetId"       text,
    "versionId"     text,
    "versionNumber" integer,
    "createdAt"     timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "TaskClientNote_source_check" CHECK (source IN ('PORTAL'))
);

CREATE INDEX IF NOT EXISTS "TaskClientNote_taskId_createdAt_idx"
    ON "TaskClientNote" ("taskId", "createdAt" DESC);

INSERT INTO "TaskClientNote" (id, "taskId", "workspaceId", source, body, "authorLabel", "assetId", "versionId",
                              "versionNumber", "createdAt")
SELECT 'backfill-' || t.id, t.id, t."workspaceId", 'PORTAL', t."clientFeedback", NULL, NULL, NULL, NULL,
       t."clientReviewedAt"
  FROM "Task" t
 WHERE t."clientFeedback" IS NOT NULL
   AND btrim(t."clientFeedback") <> ''
   AND t."clientReviewedAt" IS NOT NULL
   AND t."workspaceId" IS NOT NULL
ON CONFLICT (id) DO NOTHING;

ALTER TABLE "Task" ADD COLUMN IF NOT EXISTS "submitNote" text;
ALTER TABLE "Task" ADD COLUMN IF NOT EXISTS "submitNoteAt" timestamp;
ALTER TABLE "Task" ADD COLUMN IF NOT EXISTS "submitNoteById" text;
