-- Deadline time zones (owner decision 2026-10-28, "absolute moment"): a task deadline stops being a Vietnam wall time and
-- becomes a moment, so each person sets and reads it in their own time zone.
--
-- Before: "Task".deadline (timestamp, no zone) held the wall time typed in Vietnam; a value at exactly 00:00:00 meant "the
-- whole day, due at its end" (TaskDeadlines.dueAt added 23:59:59). The server runs TZ=UTC, so every other moment of the
-- schema ("createdAt", "completedAt", ...) is already a UTC wall time in a plain timestamp column.
--
-- After: "Task".deadline keeps its column type and joins that convention: it is the DUE MOMENT as a UTC wall time. Two new
-- columns say how it was set:
--   "deadlineAllDay"    true = the whole calendar day in "deadlineTimeZone"; deadline is then 23:59:59 of that local day,
--                       converted to UTC (the "date" of the deadline is that local date in its zone)
--   "deadlineTimeZone"  IANA zone of whoever set it ('Asia/Ho_Chi_Minh', 'Europe/London', ...); NULL only when the task has
--                       never had a deadline (readers treat NULL as 'Asia/Ho_Chi_Minh')
-- So "is it due?" is one comparison with the UTC now, for every zone, in Java and in SQL alike.
--
-- Conversion of the existing data (every value is Vietnam wall time; Vietnam has no daylight saving, UTC+7 all year):
--   time part 00:00:00  -> all day in Asia/Ho_Chi_Minh: (date 23:59:59 in Vietnam) as UTC  = date 16:59:59 UTC
--   any other time      -> that Vietnam wall time as UTC                                   = value - 7 hours
-- Applied with the SAME rule to every column that holds such a value, so the comparisons between them keep matching:
--   "Task".deadline, "Task"."deadlineAtCompletion" (the trigger Task_stamp_completion copies deadline into it),
--   "TaskDeadlineMark".deadline (the sweep's once-per-deadline key: m.deadline = t.deadline must still hold, or every
--   reminder and overdue notice would be sent a second time), "ClientTaskRequest"."desiredDeadline" (+ its own two
--   columns, copied into the task on accept). "WorkspaceSettings"."markOverdueAndRemindSince" (when switch C3 was turned
--   on, stamped in the deadlines' frame) is a plain moment: Vietnam wall time -> UTC, no all-day rule.
-- Pure calendar dates stay dates: "Client" project dates (V56, date), "HqItem"."dueDate" (V36, date), availability rows
-- (their own "timezone" column). "Invoice"."dueDate" is an invoice field, not a task deadline, and is not touched.
--
-- "User"."timeZone" (IANA, NULL = Asia/Ho_Chi_Minh): the zone notices, e-mails and exports use for that person.
--
-- Replay-safe: the conversion runs only while "Task"."deadlineTimeZone" (resp. "ClientTaskRequest"."desiredDeadlineTimeZone")
-- does not exist yet, in the same transaction that adds it, so running this file a second time converts nothing twice.
-- The V51 touch trigger is disabled around the Task rewrite: converting a stored value is not an edit, and must not float
-- every task with a deadline to the top of "recently modified".

ALTER TABLE "User" ADD COLUMN IF NOT EXISTS "timeZone" text;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = 'Task' AND column_name = 'deadlineTimeZone') THEN

        ALTER TABLE "Task"
            ADD COLUMN "deadlineAllDay"   boolean NOT NULL DEFAULT false,
            ADD COLUMN "deadlineTimeZone" text;

        ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";

        UPDATE "Task"
           SET "deadlineAllDay"       = (COALESCE(deadline, "deadlineAtCompletion")::time = time '00:00'),
               "deadlineTimeZone"     = 'Asia/Ho_Chi_Minh',
               deadline               = CASE
                   WHEN deadline IS NULL THEN NULL
                   WHEN deadline::time = time '00:00'
                       THEN ((deadline::date + time '23:59:59') AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC'
                   ELSE (deadline AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC' END,
               "deadlineAtCompletion" = CASE
                   WHEN "deadlineAtCompletion" IS NULL THEN NULL
                   WHEN "deadlineAtCompletion"::time = time '00:00'
                       THEN (("deadlineAtCompletion"::date + time '23:59:59') AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC'
                   ELSE ("deadlineAtCompletion" AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC' END
         WHERE deadline IS NOT NULL OR "deadlineAtCompletion" IS NOT NULL;

        ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";

        -- The marks are part of a primary key: rewritten through a copy (an in-place UPDATE could collide transiently with a
        -- row not converted yet). Two old marks that now name the same moment (a 00:00 and a 23:59:59 deadline of one day)
        -- stand for the same event: one is kept.
        CREATE TEMP TABLE deadline_mark_conversion ON COMMIT DROP AS
            SELECT "taskId", kind, "userId", "createdAt",
                   CASE WHEN deadline::time = time '00:00'
                        THEN ((deadline::date + time '23:59:59') AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC'
                        ELSE (deadline AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC' END AS deadline
              FROM "TaskDeadlineMark";
        DELETE FROM "TaskDeadlineMark";
        INSERT INTO "TaskDeadlineMark" ("taskId", kind, deadline, "userId", "createdAt")
        SELECT "taskId", kind, deadline, "userId", "createdAt" FROM deadline_mark_conversion
        ON CONFLICT DO NOTHING;
        DROP TABLE deadline_mark_conversion;

        UPDATE "WorkspaceSettings"
           SET "markOverdueAndRemindSince" = ("markOverdueAndRemindSince" AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC'
         WHERE "markOverdueAndRemindSince" IS NOT NULL;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
                    WHERE table_schema = current_schema() AND table_name = 'ClientTaskRequest'
                      AND column_name = 'desiredDeadlineTimeZone') THEN

        ALTER TABLE "ClientTaskRequest"
            ADD COLUMN "desiredDeadlineAllDay"   boolean NOT NULL DEFAULT false,
            ADD COLUMN "desiredDeadlineTimeZone" text;

        UPDATE "ClientTaskRequest"
           SET "desiredDeadlineAllDay"   = ("desiredDeadline"::time = time '00:00'),
               "desiredDeadlineTimeZone" = 'Asia/Ho_Chi_Minh',
               "desiredDeadline"         = CASE
                   WHEN "desiredDeadline"::time = time '00:00'
                       THEN (("desiredDeadline"::date + time '23:59:59') AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC'
                   ELSE ("desiredDeadline" AT TIME ZONE 'Asia/Ho_Chi_Minh') AT TIME ZONE 'UTC' END
         WHERE "desiredDeadline" IS NOT NULL;
    END IF;
END $$;
