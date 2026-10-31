-- Plan B only (CUTOVER_2026_10_31_PLAN.md): move the legacy trials from 15/11 to 30/11 24:00 VN.
-- Run by 11/11. The janitor sends its one trial-ending notice 3 days before the end date, and marks trials EXPIRED after it;
-- this script does not match rows that already changed.
--   docker exec -i hustlytasker-local-db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < extend-legacy-trials.sql
\set ON_ERROR_STOP on
BEGIN;

WITH moved AS (
    UPDATE "PlanSubscription"
    SET "trialEndsAt" = TIMESTAMP '2026-11-30 17:00:00',
        "updatedAt" = now() AT TIME ZONE 'UTC',
        version = version + 1
    WHERE status = 'TRIALING'
      AND "paddleSubscriptionId" IS NULL
      AND "trialEndsAt" = TIMESTAMP '2026-11-15 17:00:00'
    RETURNING id, "ownerProfileId"
)
INSERT INTO "SubscriptionEvent" (id, "subscriptionId", "profileId", type, "fromStatus", "toStatus", source, note, "occurredAt")
SELECT gen_random_uuid()::text, id, "ownerProfileId", 'trial_extended', 'TRIALING', 'TRIALING', 'SYSTEM',
       'Plan B: Paddle not live by 11/11', now() AT TIME ZONE 'UTC'
FROM moved;

SELECT "trialEndsAt", count(*) FROM "PlanSubscription" WHERE status = 'TRIALING' GROUP BY 1 ORDER BY 1;
COMMIT;
