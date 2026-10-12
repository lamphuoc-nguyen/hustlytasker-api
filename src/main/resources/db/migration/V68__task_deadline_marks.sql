-- Status automation v2, W2 (spec sections 9.6, 11, R8): deadline reminders and overdue notices, each sent ONCE per
-- deadline value — so setting a new deadline re-arms them.
--
-- 1) The 1h reminder gets its own notification type (the 24h one keeps TASK_DEADLINE_APPROACHING). Like the two deadline
--    types already there, it bypasses digest and quiet hours (NotificationBypassConfig). Not used in this migration, so
--    adding the enum value in the same transaction is allowed.
ALTER TYPE public."NotificationType" ADD VALUE 'TASK_DEADLINE_IMMINENT';

-- 2) What the deadline sweep has already done for one (task, kind, deadline[, person]). The sweep claims a row with
--    INSERT ... ON CONFLICT DO NOTHING before it notifies: the instance (or re-run) that inserts sends, every other one
--    does nothing — R8 without reading Notification rows, which their owner can hard-delete ("clear archived").
--
--   kind        REMIND_24H, REMIND_1H  the editor's reminders (userId = that editor: a reassigned task reminds the new one)
--               OVERDUE_D1             production task turned Quá hạn: editor + manager told (task-level, userId = '')
--               OVERDUE_D2             review-group task past its deadline, status unchanged: manager (+ editor) told
--               C3_OFF                 D1 would have run but switch C3 was off: the skip is in the status history once
--               C3_OFF_REVIEW          a review-group task's deadline passed while C3 was off (no history row: D2 moves
--                                      nothing). Both C3 marks also keep that deadline from being flipped or announced
--                                      once C3 is back on (spec 7.1: no retroactive effect)
--   deadline    the deadline value the row is about; a new deadline is a new row
--
-- A rollover copy inherits its source's rows (same deadline, same work), so the new month does not repeat a notice; the
-- source, left live in the old month, is no longer swept at all (see 3).
CREATE TABLE "TaskDeadlineMark" (
    "taskId"    text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    kind        text      NOT NULL
                          CONSTRAINT "TaskDeadlineMark_kind_check"
                              CHECK (kind IN ('REMIND_24H', 'REMIND_1H', 'OVERDUE_D1', 'OVERDUE_D2', 'C3_OFF',
                                              'C3_OFF_REVIEW')),
    deadline    timestamp NOT NULL,
    "userId"    text      NOT NULL DEFAULT '',
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "TaskDeadlineMark_pkey" PRIMARY KEY ("taskId", kind, deadline, "userId")
);

-- 3) The sweep skips a task that a rollover carried into a newer month: the copy's first history row is
--    (trigger ROLLOVER, reason 'rolledOverFrom:<source id>'), and every finder asks "is there one for me?" per task. A small
--    partial index answers that without scanning the whole history on every 5-minute run.
CREATE INDEX "TaskStatusHistory_rolled_over_from_idx" ON "TaskStatusHistory" (reason) WHERE "trigger" = 'ROLLOVER';
