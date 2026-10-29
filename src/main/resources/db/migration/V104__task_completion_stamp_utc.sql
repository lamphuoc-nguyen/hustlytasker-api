-- SQL_AUDIT_FIX_CHECKLIST C3 (OPEN_ITEMS N81, 2026-10-29) — "completedAt" is stamped in UTC whatever the session's zone.
--
-- V48 stamped localtimestamp, i.e. the database SESSION's zone, which is the zone of the JVM that opened the connection.
-- Production and CI run TZ=UTC, so every stored value is already UTC and nothing changes there; a developer machine on
-- Vietnam time stamped Vietnam wall time instead. The API now reads "completedAt" as UTC and converts it to Vietnam time
-- before comparing it with a deadline (TaskDeadlines.toZone), so the stamp must not depend on who opened the session.
-- Existing rows are left as they are.
--
-- Rollback (manual): re-run the CREATE OR REPLACE FUNCTION body of V48; DELETE FROM flyway_schema_history WHERE version = '104';
-- together with the API from before this migration.

SET LOCAL lock_timeout = '10s';

CREATE OR REPLACE FUNCTION task_stamp_completion() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status = 'Hoàn tất' THEN
            NEW."completedAt" := now() AT TIME ZONE 'UTC';
            NEW."deadlineAtCompletion" := NEW.deadline;
        END IF;
    ELSIF NEW.status = 'Hoàn tất' AND OLD.status IS DISTINCT FROM 'Hoàn tất' THEN
        NEW."completedAt" := now() AT TIME ZONE 'UTC';
        -- OLD: the same UPDATE usually nulls the deadline as it completes.
        NEW."deadlineAtCompletion" := OLD.deadline;
    ELSIF OLD.status = 'Hoàn tất' AND NEW.status IS DISTINCT FROM 'Hoàn tất' THEN
        NEW."completedAt" := NULL;
        NEW."deadlineAtCompletion" := NULL;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
