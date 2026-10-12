-- Status automation v2, switch T5 "Remind when a task sits still" (spec 7.3 T5, T5a-T5i, section 11 last row, AC43-AC46).
--
-- T5 counts 24h x N from the moment a task ENTERED its current status, reminds at most once per entry, and restarts the
-- count when the task leaves and comes back. Neither fact was stored: TaskStatusHistory only knows the moves that wrote a
-- row (before V67 a manual move wrote none), and "updatedAt" moves on every edit.
--
-- 1) "statusChangedAt" — when the task entered its current status. Stamped by a trigger on EVERY path that writes status
--    (menu, drag, bulk, MCP, portal, review flips, the deadline cron, rollover...) instead of trusting each path to
--    remember — the V48 lesson (rule x path). Only a REAL change stamps it: an UPDATE that writes the same status again
--    (a no-op CAS, a whole-entity save) leaves it alone. Clock: localtimestamp, the database session's local time, which the
--    app's connection sets to its own zone — the clock every other LocalDateTime column of "Task" uses (V48, V51).
--    On INSERT a value the app passes is kept (a rollover copy carries its source's entry time: copying a task into the new
--    month is not a new entry into its status); otherwise the row's insert time.
--
-- 2) "idleRemindedForStatusAt" — the T5 dedupe stamp: the "statusChangedAt" of the entry that was already reminded about.
--    The reminder job claims an entry with ONE conditional UPDATE (SET it = "statusChangedAt" WHERE it differs, with the
--    switch, the sub-item and the threshold re-checked in the same statement) and only the run whose UPDATE landed sends:
--    at most one reminder per entry, whatever re-runs or instances (R8), and none once the switch is off (R12). Re-entering
--    the status moves "statusChangedAt", so the stamp no longer matches and the count restarts (T5f). Not kept in
--    Notification rows: their owner can hard-delete them ("clear archived") and the cleanup job removes old ones.
ALTER TABLE "Task"
    ADD COLUMN "statusChangedAt"         timestamp,
    ADD COLUMN "idleRemindedForStatusAt" timestamp;

-- Backfill: the latest recorded move (outcome CHANGED) when it is the move INTO the current status; otherwise the current
-- status was entered later by a path that wrote no row (before V67), at an unknown time, and "updatedAt" is the best bound
-- left. The touch trigger (V51) is held off for this one statement: the backfill is not an edit of any task, and letting
-- it run would set every task's "updatedAt" to the migration's time ("recently modified" order, folder activity).
-- Like V63's backfill, this UPDATE re-checks task_status_known_value (V7) on every row.
ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";

UPDATE "Task" t
   SET "statusChangedAt" = COALESCE(
           (SELECT CASE WHEN h."toStatus" = t.status THEN h."createdAt" END
              FROM "TaskStatusHistory" h
             WHERE h."taskId" = t.id AND h.outcome = 'CHANGED'
             ORDER BY h."createdAt" DESC, h.id DESC
             LIMIT 1),
           t."updatedAt",
           t."createdAt");

ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";

ALTER TABLE "Task"
    ALTER COLUMN "statusChangedAt" SET DEFAULT localtimestamp,
    ALTER COLUMN "statusChangedAt" SET NOT NULL;

CREATE FUNCTION task_stamp_status_changed() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW."statusChangedAt" := COALESCE(NEW."statusChangedAt", localtimestamp);
    ELSIF NEW.status IS DISTINCT FROM OLD.status THEN
        NEW."statusChangedAt" := localtimestamp;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER "Task_stamp_status_changed"
    BEFORE INSERT OR UPDATE OF status ON "Task"
    FOR EACH ROW EXECUTE FUNCTION task_stamp_status_changed();

-- 3) A T5 claim writes only "idleRemindedForStatusAt": bookkeeping, not an edit (T5g: a reminder never touches status,
--    deadline or pay). The V51 touch trigger would otherwise re-stamp "updatedAt" and float a task nobody changed to the
--    top of "recently modified". Same function, one early return: when the dedupe stamp is the ONLY column that moved.
--    Every other UPDATE behaves exactly as before (the trigger's WHEN clause still filters out no-op updates).
CREATE OR REPLACE FUNCTION task_touch_updated_at() RETURNS trigger AS $$
BEGIN
    IF NEW."idleRemindedForStatusAt" IS DISTINCT FROM OLD."idleRemindedForStatusAt"
       AND (to_jsonb(NEW) - 'idleRemindedForStatusAt') = (to_jsonb(OLD) - 'idleRemindedForStatusAt') THEN
        RETURN NEW;
    END IF;
    NEW."updatedAt" := localtimestamp;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- 4) The reminder's own notification type (in-app + email through the notification email gate). It follows each person's
--    digest and quiet-hours preferences — unlike the deadline types it is not time-critical to the minute. Not used in
--    this migration, so adding the value in the same transaction is allowed (as V68).
ALTER TYPE public."NotificationType" ADD VALUE 'TASK_IDLE_REMINDER';
