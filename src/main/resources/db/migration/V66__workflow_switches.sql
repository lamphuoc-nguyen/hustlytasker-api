-- Status automation v2 (spec sections 7.3-7.5): the rest of the "Media & workflow" switches, per workspace.
-- Existing rows get the defaults below; a workspace with no row still runs on the entity defaults (same values).
--
--   C1 moveToReviewWhenReady  — a finished cut moves the task into review (V1, E1, E1b).                       ON
--   C2 moveOnClientChanges    — the client's "Request changes" moves the task (V5); T2 only acts while C2 is on. ON
--   C3 markOverdueAndRemind   — tasks past their deadline turn overdue, and 24h/1h reminders go out (D1, D2).    ON
--   T4 lockStatusForEditors   — editors lose drag and the status menu; guided buttons stay.                      OFF
--   T5 remindWhenIdle         — remind whoever holds up a task after N days in a waiting status, once per entry. OFF
--        idleManagerReview*   — waiting for manager review (A2, A4, A7), default 1 day
--        idleEditorFix*       — waiting for the editor's fix (A3, A6), default 1 day
--        idleClient*          — waiting for the client (A5), default 3 days
--      The sub-items start enabled so turning T5 on gives 1 / 1 / 3 days at once; day counts are whole days 1..30.
ALTER TABLE "WorkspaceSettings"
    ADD COLUMN "moveToReviewWhenReady"    boolean NOT NULL DEFAULT true,
    ADD COLUMN "moveOnClientChanges"      boolean NOT NULL DEFAULT true,
    ADD COLUMN "markOverdueAndRemind"     boolean NOT NULL DEFAULT true,
    ADD COLUMN "lockStatusForEditors"     boolean NOT NULL DEFAULT false,
    ADD COLUMN "remindWhenIdle"           boolean NOT NULL DEFAULT false,
    ADD COLUMN "idleManagerReviewEnabled" boolean NOT NULL DEFAULT true,
    ADD COLUMN "idleManagerReviewDays"    integer NOT NULL DEFAULT 1,
    ADD COLUMN "idleEditorFixEnabled"     boolean NOT NULL DEFAULT true,
    ADD COLUMN "idleEditorFixDays"        integer NOT NULL DEFAULT 1,
    ADD COLUMN "idleClientEnabled"        boolean NOT NULL DEFAULT true,
    ADD COLUMN "idleClientDays"           integer NOT NULL DEFAULT 3;

ALTER TABLE "WorkspaceSettings"
    ADD CONSTRAINT "WorkspaceSettings_idleDays_check"
        CHECK ("idleManagerReviewDays" BETWEEN 1 AND 30
           AND "idleEditorFixDays" BETWEEN 1 AND 30
           AND "idleClientDays" BETWEEN 1 AND 30);

-- T2 (reopenAfterClientFeedback) must not act on client comments written before it was switched on (section 7.1: a
-- switch takes effect from Save, never retroactively). The service stamps this when T2 is switched on and clears it
-- when T2 is switched off. Rows where T2 is already on start counting from this migration.
ALTER TABLE "WorkspaceSettings"
    ADD COLUMN "reopenAfterClientFeedbackSince" timestamp;

UPDATE "WorkspaceSettings"
   SET "reopenAfterClientFeedbackSince" = now()
 WHERE "reopenAfterClientFeedback";
