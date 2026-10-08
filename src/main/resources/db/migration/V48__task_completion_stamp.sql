-- Velox analytics (VX-E17): "on-time delivery" needs, for each completed task, WHEN it was completed and the due date it
-- had at that moment. Neither survived before: completing a task clears its deadline (F04 D2 — so the overdue cron
-- leaves it alone), and only review-driven moves write TaskStatusHistory, so a task completed from the status menu left
-- no trace of when.
--
-- A trigger stamps both on EVERY path that completes a task — the status menu, bulk moves, the review page's confirm,
-- a client's approval on the portal — instead of trusting each code path to remember (the rule × path lesson). Times
-- are the database session's local time, which the app's connection sets to its own zone — the same clock every other
-- LocalDateTime in "Task" uses. Reopening a completed task clears the stamp; completing it again stamps anew.
ALTER TABLE "Task"
    ADD COLUMN "completedAt"          timestamp,
    ADD COLUMN "deadlineAtCompletion" timestamp;

CREATE FUNCTION task_stamp_completion() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status = 'Hoàn tất' THEN
            NEW."completedAt" := localtimestamp;
            NEW."deadlineAtCompletion" := NEW.deadline;
        END IF;
    ELSIF NEW.status = 'Hoàn tất' AND OLD.status IS DISTINCT FROM 'Hoàn tất' THEN
        NEW."completedAt" := localtimestamp;
        -- OLD: the same UPDATE usually nulls the deadline as it completes.
        NEW."deadlineAtCompletion" := OLD.deadline;
    ELSIF OLD.status = 'Hoàn tất' AND NEW.status IS DISTINCT FROM 'Hoàn tất' THEN
        NEW."completedAt" := NULL;
        NEW."deadlineAtCompletion" := NULL;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER "Task_stamp_completion"
    BEFORE INSERT OR UPDATE OF status ON "Task"
    FOR EACH ROW EXECUTE FUNCTION task_stamp_completion();

-- Tasks completed before this migration: when, from the last recorded move into "Hoàn tất" where there is one. Their
-- due date at completion is gone (it was cleared), so they stay out of on-time — "no due date recorded", not "late".
UPDATE "Task" t
   SET "completedAt" = h.at
  FROM (SELECT "taskId", max("createdAt") AS at FROM "TaskStatusHistory" WHERE "toStatus" = 'Hoàn tất' GROUP BY "taskId") h
 WHERE h."taskId" = t.id AND t.status = 'Hoàn tất';
