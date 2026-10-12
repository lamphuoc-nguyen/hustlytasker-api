-- Status automation v2, wave 5 review fixes. Three independent additions; nothing existing is rewritten.

-- 1) Switch T5 (spec 7.3, 11-G2) — "Task"."clientAnsweredAt": when the client last ANSWERED (clientReview became APPROVED
--    or CHANGES), on every path that writes it (/r/ decision, portal approve / request changes, T2's reopen), stamped by a
--    trigger rather than by each path (the V48/V72 lesson). An A5 the client answered waits for the MANAGER from that
--    moment: the reminder job counts the manager's wait from GREATEST("statusChangedAt", "clientAnsweredAt") and uses the
--    same value as its dedupe stamp, so a manager just told "the client approved vN" is not also told he has been waiting
--    for days, and an A5 already reminded as "waiting for the client" is reminded again if he then sits on the answer.
--    Deliberately NOT "clientReviewedAt": that column means "a portal approval covers the cuts ready by then" for the
--    client-download rule (ClientDownloadRule), and stamping it on a /r/ approval would unlock outputs nobody approved.
--    Not mapped on the entity: only the reminder SQL reads it, and a whole-entity save can then never write it back.
--    No backfill: NULL counts from the status entry, exactly as before this migration.
ALTER TABLE "Task" ADD COLUMN "clientAnsweredAt" timestamp;

CREATE FUNCTION task_stamp_client_answered() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW."clientReview" IN ('APPROVED', 'CHANGES') THEN
            NEW."clientAnsweredAt" := COALESCE(NEW."clientAnsweredAt", localtimestamp);
        END IF;
    ELSIF NEW."clientReview" IS DISTINCT FROM OLD."clientReview" AND NEW."clientReview" IN ('APPROVED', 'CHANGES') THEN
        NEW."clientAnsweredAt" := localtimestamp;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER "Task_stamp_client_answered"
    BEFORE INSERT OR UPDATE OF "clientReview" ON "Task"
    FOR EACH ROW EXECUTE FUNCTION task_stamp_client_answered();

-- 2) Client contacts (W5-C) — an email opt-out belongs to the ADDRESS, per agency profile, not to one contact row. V73 kept
--    it on "ClientContact"."emailUnsubscribedAt" and cleared it whenever the agency edited the address, so editing the
--    address away and back, archiving and re-creating the contact, or a second contact row with the same address all
--    wrote to a person who had clicked Unsubscribe. This table is the source of truth: "unsubscribe" inserts here, and
--    "emailUnsubscribedAt" becomes a copy kept in step by the service (every contact of the profile with that address on
--    unsubscribe; recomputed from this table whenever an address is set). Nothing ever deletes a row here.
CREATE TABLE "ClientEmailOptOut" (
    "profileId" text      NOT NULL,
    email       text      NOT NULL,
    "contactId" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "ClientEmailOptOut_pkey" PRIMARY KEY ("profileId", email)
);

INSERT INTO "ClientEmailOptOut" ("profileId", email, "contactId", "createdAt")
SELECT DISTINCT ON ("profileId", email) "profileId", email, id, "emailUnsubscribedAt"
  FROM "ClientContact"
 WHERE email IS NOT NULL AND "emailUnsubscribedAt" IS NOT NULL
 ORDER BY "profileId", email, "emailUnsubscribedAt", id;

UPDATE "ClientContact" c
   SET "emailUnsubscribedAt" = o."createdAt"
  FROM "ClientEmailOptOut" o
 WHERE o."profileId" = c."profileId" AND o.email = c.email AND c."emailUnsubscribedAt" IS NULL;

-- 3) Personal links (W5-C) — which "ShareLinkUnlock" a personal-link open minted for its session (password-protected
--    client links: the contact never learns the password). Revoking the invite, archiving the contact, or the contact no
--    longer fitting the task's brand/project now expires that unlock together with the session; before, the unlock stayed
--    valid for its 24h and let the person type any name on /r/ and decide. SET NULL: the janitor deletes expired unlocks.
ALTER TABLE "ClientInviteSession"
    ADD COLUMN "shareLinkUnlockId" text
        CONSTRAINT "ClientInviteSession_shareLinkUnlockId_fkey" REFERENCES "ShareLinkUnlock" (id) ON DELETE SET NULL;
