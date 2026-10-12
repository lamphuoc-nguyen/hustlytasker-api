-- Status automation v2 — owner decision 2026-10-04 (overrides spec sections 17/18 item 5): EVERY "Media & workflow"
-- automation switch is OFF by default, and is turned OFF now for every existing workspace too, including agencies that had
-- switched T1-T3 on themselves. An agency turns on what it wants from Settings; nothing moves a task by itself until then.
--
--   C1 moveToReviewWhenReady           ON  -> OFF (default and every row)
--   C2 moveOnClientChanges             ON  -> OFF (default and every row; T2 does nothing while C2 is off anyway)
--   C3 markOverdueAndRemind            ON  -> OFF (default and every row)
--   T1 advanceParentOnOutputsApproved  already OFF by default (V46) — every row forced off
--   T2 reopenAfterClientFeedback       already OFF by default (V46) — every row forced off, its start stamp cleared
--   T3 autoSubmitRevisedVersions       already OFF by default (V46) — every row forced off
--   T4 lockStatusForEditors            already OFF by default (V66) — every row forced off
--   T5 remindWhenIdle                  already OFF by default (V66) — every row forced off. The sub-items (enabled, 1 / 1 / 3
--                                      days) are left as they are: the master switch gates them, and turning T5 back on
--                                      gives the agency the values it last chose.
--
-- What stays ALWAYS ON, whatever the switches (no column, nothing here touches it): V7 — a new cut while the task is in the
-- client group revokes the client link and tells the manager; R1 — an event never reopens a closed task; the status
-- history rows (SWITCH_OFF skip rows included); the event dedupe and the CAS on the task's version.
--
-- Not an admin's save: no audit row is written, and "updatedById"/"updatedAt" keep naming the last admin save. A workspace
-- without a row already runs on the entity defaults (WorkspaceSettings / AutomationSwitches), which this migration matches,
-- and the first save's INSERT ... ON CONFLICT DO NOTHING (WorkspaceSettingsRepository) relies on these column defaults.
-- V66 is not edited: it is already applied everywhere.
ALTER TABLE "WorkspaceSettings"
    ALTER COLUMN "moveToReviewWhenReady" SET DEFAULT false,
    ALTER COLUMN "moveOnClientChanges"   SET DEFAULT false,
    ALTER COLUMN "markOverdueAndRemind"  SET DEFAULT false;

UPDATE "WorkspaceSettings"
   SET "moveToReviewWhenReady"          = false,
       "moveOnClientChanges"            = false,
       "markOverdueAndRemind"           = false,
       "advanceParentOnOutputsApproved" = false,
       "reopenAfterClientFeedback"      = false,
       "reopenAfterClientFeedbackSince" = NULL,
       "autoSubmitRevisedVersions"      = false,
       "lockStatusForEditors"           = false,
       "remindWhenIdle"                 = false
 WHERE "moveToReviewWhenReady"
    OR "moveOnClientChanges"
    OR "markOverdueAndRemind"
    OR "advanceParentOnOutputsApproved"
    OR "reopenAfterClientFeedback"
    OR "reopenAfterClientFeedbackSince" IS NOT NULL
    OR "autoSubmitRevisedVersions"
    OR "lockStatusForEditors"
    OR "remindWhenIdle";
