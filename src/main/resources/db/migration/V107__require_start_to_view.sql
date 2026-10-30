-- Start gate (owner decisions 2026-10-28, QA BUG-START-001, QA-OUTPUT/start-gate/CONTRACT.md) — a NEW switch, separate from
-- T4 ("lockStatusForEditors", which only locks editors' free status moves): "Require Start before editors see a task".
-- While it is on, the assigned editor of a task still in "Nhận task" (not started) gets the task without its content
-- (contentLocked = true) and 403 / 1550 on the task's content endpoints, until they press Start. Owner / Supervisor
-- (ADMIN) / the task's Manager are never gated. The rule lives in one place: task.util.StartGate.
--
-- Additive only: one boolean column, NOT NULL DEFAULT false — every existing workspace keeps today's behaviour, and a
-- workspace without a "WorkspaceSettings" row already runs on the entity default (false), which this default matches (the
-- first save's INSERT ... ON CONFLICT DO NOTHING relies on it). Changed through PATCH /workspaces/{ws}/settings with the
-- same permission (ADMIN) and the same per-setting audit row as its neighbours.
--
-- Idempotent (IF NOT EXISTS). A NOT NULL column with a constant default is metadata-only on PostgreSQL 11+ (no rewrite);
-- lock_timeout bounds the brief ACCESS EXCLUSIVE lock, as in V101.
--
-- Rollback (manual): ALTER TABLE "WorkspaceSettings" DROP COLUMN IF EXISTS "requireStartToView";
--                    DELETE FROM flyway_schema_history WHERE version = '107';
-- and deploy an API build from before this migration.

SET LOCAL lock_timeout = '10s';

ALTER TABLE "WorkspaceSettings" ADD COLUMN IF NOT EXISTS "requireStartToView" boolean NOT NULL DEFAULT false;
