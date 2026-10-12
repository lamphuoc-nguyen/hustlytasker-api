-- QA R1 VQ-35 — one account per e-mail address, case-insensitively.
--
-- V1 baseline only has a plain index on "User".email, so two accounts could share an address (in the same or another case) and
-- every look-up by e-mail then failed. The app now stores e-mails trimmed and lower-cased, looks them up case-insensitively and
-- turns a duplicate into the business error 1002 (USER_ALREADY_EXISTS); this index is the last line against two writers racing.
--
-- It must never fail a deploy: if the database ALREADY holds addresses shared by several accounts, the index is NOT created and the
-- migration only raises a WARNING with the number of such addresses (no address is printed). The app-level checks still protect
-- new writes, and look-ups stay deterministic (oldest account first) instead of failing. Accounts are never merged or deleted here:
-- an owner resolves the duplicates by hand, then a later migration (or re-running this block) creates the index.
--
-- Read-only check an owner can run first (counts only):
--   SELECT count(*) AS shared_addresses, coalesce(sum(n), 0) AS accounts_involved
--   FROM (SELECT count(*) AS n FROM "User" WHERE email IS NOT NULL GROUP BY lower(email) HAVING count(*) > 1) d;
--
-- NULL e-mails do not collide (a UNIQUE index treats NULLs as distinct). Idempotent: safe to re-run.
DO $$
DECLARE
    shared_addresses integer;
BEGIN
    SELECT count(*) INTO shared_addresses
    FROM (SELECT 1 FROM "User" WHERE email IS NOT NULL GROUP BY lower(email) HAVING count(*) > 1) d;

    IF shared_addresses = 0 THEN
        CREATE UNIQUE INDEX IF NOT EXISTS "User_email_lower_key" ON "User" USING btree (lower(email));
    ELSE
        RAISE WARNING 'V78: % e-mail address(es) are shared by more than one "User" row (ignoring case); unique index "User_email_lower_key" was NOT created. Resolve the duplicates, then create it.', shared_addresses;
    END IF;
END $$;
