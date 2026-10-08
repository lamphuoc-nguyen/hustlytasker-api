-- OC D5 (OPEN_ITEMS N58, AF-20): "Task"."updatedAt" never moved after insert. BaseEntity fills it through the JPA auditing
-- listener, which only runs on an entity save/flush — but rule A4 routes EVERY task edit through a bulk JPQL CAS UPDATE
-- (casUpdateStatus, casAssign, casClaim, casReturn, casUpdateDetails, casUpdateClientReview, settleGuestClientReview,
-- revokeClientExposure*, casApproveByClient, casRequestChangesByClient, claim/reverse…ForInvoice, casSaveDocument — 15
-- statements, Velox added one more after the plan was written), and bulk UPDATEs bypass the listener. Only casSetProjectFolder
-- remembered to set the column by hand. Result: every "recently modified" read sorted by creation time, and imported rows
-- kept the legacy value forever.
--
-- Same lesson as V48 (rule × path): stamp it in ONE place that every path goes through, instead of trusting each of 15
-- statements — and every future one — to remember. BEFORE UPDATE, only when the row actually changes (a CAS that loses on
-- version updates 0 rows and never reaches the trigger anyway; a no-op UPDATE is left alone). localtimestamp = the session's
-- local time, the clock every other LocalDateTime column in "Task" uses (see V48). An entity save still sets the column
-- itself; the trigger re-stamps it with the same clock, a difference of milliseconds.
CREATE FUNCTION task_touch_updated_at() RETURNS trigger AS $$
BEGIN
    NEW."updatedAt" := localtimestamp;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER "Task_touch_updated_at"
    BEFORE UPDATE ON "Task"
    FOR EACH ROW
    WHEN (OLD.* IS DISTINCT FROM NEW.*)
    EXECUTE FUNCTION task_touch_updated_at();
