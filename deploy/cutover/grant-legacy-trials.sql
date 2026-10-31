-- One-off, cutover night only (CUTOVER_2026_10_31_PLAN.md step 4b): every Profile that came over from Neon gets a TRIALING
-- subscription ending 15/11 24:00 VN. Plan B moves that date with extend-legacy-trials.sql.
-- Same rows as SubscriptionServiceImpl.startTrial, except the end date. Hustly Team and Vincent exceed the Studio seat cap.
-- Run on the new VPS after neon-sync.sh, before .com opens:
--   docker exec -i hustlytasker-local-db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < grant-legacy-trials.sql
\set ON_ERROR_STOP on
BEGIN;

CREATE TEMP TABLE legacy_trial ON COMMIT DROP AS
SELECT p.id AS profile_id,
       a."userId" AS user_id,
       gen_random_uuid()::text AS subscription_id,
       CASE p.id
           WHEN '61f25775-eb95-4ece-96e8-99ae97542af1' THEN 'SCALE'
           WHEN '0199089f-026d-48d1-b878-0aec51f228cc' THEN 'AGENCY'
           ELSE 'STUDIO'
       END AS plan_code
FROM "Profile" p
JOIN "ProfileAccess" a ON a."profileId" = p.id AND a.role = 'OWNER'
WHERE NOT EXISTS (SELECT 1 FROM "PlanSubscription" s WHERE s."ownerProfileId" = p.id)
  AND NOT EXISTS (SELECT 1 FROM "PlanSubscriptionMember" m WHERE m."profileId" = p.id);

INSERT INTO "PlanSubscription" (id, "ownerProfileId", "planCode", status, "billingInterval", "trialEndsAt", "updatedAt")
SELECT subscription_id, profile_id, plan_code, 'TRIALING', 'MONTH', TIMESTAMP '2026-11-15 17:00:00', now() AT TIME ZONE 'UTC'
FROM legacy_trial;

INSERT INTO "PlanSubscriptionMember" (id, "subscriptionId", "profileId", "addedAt")
SELECT gen_random_uuid()::text, subscription_id, profile_id, now() AT TIME ZONE 'UTC'
FROM legacy_trial;

-- PK is userId: a person owning several profiles still has one trial on record, as startTrial enforces.
INSERT INTO "PlanTrialGrant" ("userId", "profileId", "subscriptionId", "grantedAt")
SELECT DISTINCT ON (user_id) user_id, profile_id, subscription_id, now() AT TIME ZONE 'UTC'
FROM legacy_trial
ORDER BY user_id, profile_id
ON CONFLICT ("userId") DO NOTHING;

INSERT INTO "SubscriptionEvent" (id, "subscriptionId", "profileId", type, "toStatus", source, note, "occurredAt")
SELECT gen_random_uuid()::text, subscription_id, profile_id, 'trial_started', 'TRIALING', 'SYSTEM',
       'cutover grant for legacy profile', now() AT TIME ZONE 'UTC'
FROM legacy_trial;

DO $$
DECLARE
    profiles bigint := (SELECT count(*) FROM "Profile");
    subs bigint := (SELECT count(*) FROM "PlanSubscription" WHERE status = 'TRIALING');
BEGIN
    IF profiles <> subs THEN
        RAISE EXCEPTION 'profiles=% but trialing subscriptions=%', profiles, subs;
    END IF;
END $$;

SELECT "planCode", status, "trialEndsAt", count(*) FROM "PlanSubscription" GROUP BY 1, 2, 3 ORDER BY 1;
SELECT count(*) AS trial_grants FROM "PlanTrialGrant";
COMMIT;
