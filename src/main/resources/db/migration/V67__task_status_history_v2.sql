-- Status automation v2, section 14 + principle 4 + R7/R8 + AC53: every change of Task.status, by ANY path, writes one
-- immutable row — and so does every automation that looked at a task and decided NOT to move it ("skipped because ...").
-- The skip rows are the ones that make "I uploaded v2 and the status is still Đang sửa" traceable.
--
-- All columns are nullable or defaulted, so every existing row stays valid: an old row is a change (outcome CHANGED).
--
--   outcome        CHANGED | SKIPPED
--   skipReason     why an automation did not move the task; present exactly on SKIPPED rows (CHECK below)
--   trigger        what set it off: VIDEO_READY, CLIENT_REQUEST_CHANGES, CLIENT_SILENCE, CRON_DEADLINE, MANUAL, DRAG, BULK,
--                  AI, PORTAL, ROLLOVER, ASSIGNMENT, MARKETPLACE, GUIDED_BUTTON, ... (TaskStatusHistory.Trigger)
--   switchCode     the Media & workflow switch behind an automatic move (C1-C3, T1-T5) or ALWAYS_ON; null when manual
--   actorType      USER | CLIENT | SYSTEM | AI — the old 3-value "source" stays, still written, for its readers
--   actorName/actorEmail  a snapshot: a client's self-declared name + email must outlive their GuestSession (SET NULL FK)
--   assetId/versionId/versionNumber  the cut and version involved — no FKs, history outlives files
--   eventKey       R8 for skip rows: the triggering event's identity, so a replayed event adds no second skip row
--
-- Why only outcome and actorType carry value-list CHECKs: those two sets are closed by definition. trigger, switchCode and
-- skipReason grow with the automations, and a CHANGED row is written in the SAME transaction as the move itself — a CHECK
-- that lagged one Java enum value behind would roll back a user's real status change. The app writes them through
-- @Enumerated(STRING) only, so the values are still machine codes (same discipline as "source" in V7).
ALTER TABLE "TaskStatusHistory"
    ADD COLUMN outcome         text NOT NULL DEFAULT 'CHANGED',
    ADD COLUMN "skipReason"    text,
    ADD COLUMN "trigger"       text,
    ADD COLUMN "switchCode"    text,
    ADD COLUMN "actorType"     text,
    ADD COLUMN "actorName"     text,
    ADD COLUMN "actorEmail"    text,
    ADD COLUMN "assetId"       text,
    ADD COLUMN "versionId"     text,
    ADD COLUMN "versionNumber" integer,
    ADD COLUMN "eventKey"      text;

ALTER TABLE "TaskStatusHistory"
    ADD CONSTRAINT task_status_history_outcome_known_value CHECK (outcome IN ('CHANGED', 'SKIPPED')),
    ADD CONSTRAINT task_status_history_actor_type_known_value
        CHECK ("actorType" IS NULL OR "actorType" IN ('USER', 'CLIENT', 'SYSTEM', 'AI')),
    ADD CONSTRAINT task_status_history_skip_reason_iff_skipped
        CHECK ((outcome = 'SKIPPED') = ("skipReason" IS NOT NULL));

-- Backfill what the old rows already tell us. Before V67 only the review module wrote rows; its VX-E06 automations named
-- themselves in "reason", the older ready-to-A2 move is recognisable by its target, and the rest were people.
UPDATE "TaskStatusHistory"
   SET "actorType" = CASE source WHEN 'GUEST' THEN 'CLIENT' WHEN 'SYSTEM' THEN 'SYSTEM' ELSE 'USER' END;

UPDATE "TaskStatusHistory" SET "trigger" = 'GUIDED_BUTTON', "switchCode" = 'T1', "actorType" = 'SYSTEM'
 WHERE reason = 'advanceParentOnOutputsApproved';
UPDATE "TaskStatusHistory" SET "trigger" = 'CLIENT_SILENCE', "switchCode" = 'T2'
 WHERE reason = 'reopenAfterClientFeedback';
UPDATE "TaskStatusHistory" SET "trigger" = 'VIDEO_READY', "switchCode" = 'T3'
 WHERE reason = 'autoSubmitRevisedVersions';
UPDATE "TaskStatusHistory" SET "trigger" = 'VIDEO_READY', "switchCode" = 'ALWAYS_ON'
 WHERE reason = 'revokeClientExposureOnNewVersion';
UPDATE "TaskStatusHistory" SET "trigger" = 'CLIENT_REQUEST_CHANGES', "switchCode" = 'C2'
 WHERE "trigger" IS NULL AND source = 'GUEST';
-- The remaining INTERNAL rows are the review page's buttons (approve & send, confirm fix, feedback done, Hoàn tất).
UPDATE "TaskStatusHistory" SET "trigger" = 'GUIDED_BUTTON'
 WHERE "trigger" IS NULL AND source = 'INTERNAL';
-- The one automation that did NOT name itself: before VX-E08 removed its caller, syncTaskFromReviewEvent moved a task
-- to A2 when a cut was ready (V1, the move C1 now switches) — source SYSTEM, no reason.
UPDATE "TaskStatusHistory" SET "trigger" = 'VIDEO_READY', "switchCode" = 'C1'
 WHERE "trigger" IS NULL AND source = 'SYSTEM' AND reason IS NULL AND "toStatus" = 'Đã nộp video (nội bộ)';
UPDATE "TaskStatusHistory" SET "trigger" = 'OTHER'
 WHERE "trigger" IS NULL;

-- Snapshot the client identity while the GuestSession rows still exist.
UPDATE "TaskStatusHistory" h
   SET "actorName" = g.name, "actorEmail" = g.email
  FROM "GuestSession" g
 WHERE h."changedByGuestSessionId" = g.id;

-- R8, enforced: one skip row per (task, event) — the event key is already namespaced by switch ("T3:<versionId>"). Two
-- deliveries of the same READY racing each other cannot both write one; the app inserts skip rows with
-- ON CONFLICT DO NOTHING, so the loser writes nothing instead of failing (TaskStatusRecorder).
CREATE UNIQUE INDEX "TaskStatusHistory_skip_event_once_idx" ON "TaskStatusHistory" ("taskId", "eventKey")
    WHERE outcome = 'SKIPPED' AND "eventKey" IS NOT NULL;
