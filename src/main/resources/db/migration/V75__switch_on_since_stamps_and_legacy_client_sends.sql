-- Status automation v2, wave 7. Three independent changes, plus the rollback notes of this release (V68-V75) at the end.

-- 1) Switch T5 "Remind when a task sits still" — owner decision 2026-10-08: switching T5 on never reminds about waits that
--    started before. "remindWhenIdleSince" is when T5 was last switched on (null while it is off), like T2's
--    "reopenAfterClientFeedbackSince" (V66): stamped when T5 goes off -> on, cleared when it goes off, stamped anew when it
--    comes back on. The reminder job counts each wait from the LATER of the status entry ("statusChangedAt", or for an A5
--    the client answered "clientAnsweredAt") and this stamp, so turning T5 on never produces a burst: a task idle for a
--    week gets its first reminder N days after T5 was switched on, if it is still waiting then.
--    Clock: the same frame as "statusChangedAt" (localtimestamp: the session's local time, which the app's connection sets
--    to its own zone — V72). A rollover copy of the settings keeps the stamp: a new month is not a new switch-on.
--
-- 2) Switch C3 "Mark overdue and remind before deadline" — spec 7.1, "no retroactive effect". Until now the only protection
--    of a deadline that passed while C3 was off was the C3 mark written by the hourly sweep at :00, so turning C3 on before
--    the next :00 (right after this release: V70 switched C3 off everywhere and no mark exists yet) flipped every task whose
--    deadline had already passed to Quá hạn and sent D1/D2. "markOverdueAndRemindSince" is when C3 was last switched on, in
--    the DEADLINES' frame (Vietnam wall time, TaskDeadlines.now — deadlines are stored as the wall time the agency typed).
--    The sweep treats a deadline that fell due before it as one that passed while C3 was off: a skip row, never a flip or a
--    notice. Stamped by the settings service only; NULL with C3 on (a row written outside it) reads as "on since always".
--    A rollover copy keeps the stamp.
--
--    Neither stamp is a setting: no audit row, not shown on the settings screen.
ALTER TABLE "WorkspaceSettings"
    ADD COLUMN "remindWhenIdleSince"       timestamp,
    ADD COLUMN "markOverdueAndRemindSince" timestamp;

-- V70 switched every automation off, so these normally match no row; a database that turned a switch on since then starts
-- counting now.
UPDATE "WorkspaceSettings" SET "remindWhenIdleSince" = localtimestamp WHERE "remindWhenIdle";
UPDATE "WorkspaceSettings" SET "markOverdueAndRemindSince" = (now() AT TIME ZONE 'Asia/Ho_Chi_Minh')
 WHERE "markOverdueAndRemind";

-- 3) Client portal (R5, W3) — the portal card preview and the Files tab show a cut only once it went out with a send
--    ("ReviewActivity" TASK_SENT_TO_CLIENT, one row per cut per send). Tasks moved into the client group before this release
--    by a plain status change — the old "Client approval" column on create, the bulk bar, MCP — have no send row at all and
--    would lose their card preview and their downloads although the client is asked to act on them. One send row per live
--    head of such a task, as of this migration: the client was shown those cuts before, and keeps seeing them. Only tasks
--    with NO send row at all, so the R5 hiding of unsent outputs on properly sent tasks is unchanged; a cut uploaded after
--    this point is ready after the row and stays hidden until it is sent. "meta" names the backfill.
INSERT INTO "ReviewActivity" (id, type, "workspaceId", "taskId", "assetId", "versionId", meta, "createdAt")
SELECT gen_random_uuid()::text, 'TASK_SENT_TO_CLIENT', a."workspaceId", a."taskId", a.id, a."currentVersionId",
       '{"backfill": "V75"}'::jsonb, localtimestamp
  FROM "ReviewAsset" a
  JOIN "Task" t ON t.id = a."taskId" AND t."workspaceId" = a."workspaceId"
 WHERE t."isArchived" = false
   AND t.status IN ('Đã gửi video (khách)', 'Đã nhận feedback (khách)', 'Đã sửa feedback (khách)')
   AND a."deletedAt" IS NULL
   AND a."currentVersionId" IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM "ReviewActivity" r WHERE r."taskId" = t.id AND r.type = 'TASK_SENT_TO_CLIENT');

-- ROLLBACK NOTES for this release (V68-V75). Flyway ignores migrations newer than the running jar, so the previous jar
-- starts on this schema, but:
--   * Deploy order: API before web. The new web app calls endpoints only this API has (/tasks/{id}/start, /submit,
--     /payroll/me/pending, /client-contacts, the personal links /r/i/{token}).
--   * Notification types added by V68, V71 and V72 are unknown to the previous NotificationType enum; Hibernate then fails
--     on such rows, which breaks the bell list and the hourly/daily digest of every affected user. BEFORE redeploying the
--     previous jar, run:
--       UPDATE "Notification" SET type = 'VIDEO_VERSION_UPLOADED'    WHERE type = 'VIDEO_VERSION_FAILED';
--       UPDATE "Notification" SET type = 'TASK_DEADLINE_APPROACHING' WHERE type = 'TASK_DEADLINE_IMMINENT';
--       UPDATE "Notification" SET type = 'TASK_STATUS_CHANGED'       WHERE type = 'TASK_IDLE_REMINDER';
--     (VIDEO_VERSION_FAILED is written on any failed upload, whatever the switches.)
--   * V70 cannot be undone: the switches agencies had on before it are not kept anywhere. The previous jar's entity
--     defaults C1-C3 to ON, so after a rollback a workspace WITHOUT a settings row runs C1-C3 on again, while every saved
--     row stays off.
--   * The new columns and tables (V67-V75) are ignored by the previous jar; leaving them in place is safe, and keeping
--     them lets this release be redeployed without data loss.
