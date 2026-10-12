-- Payroll period, round A (KE-HOACH-KY-LUONG.md §2.4, §4.2, §10.4): top bonuses as a list of tiers per agency profile.
--
-- "BonusTier" replaces the three fixed top-1/2/3 cells of "BonusConfig": rank 1..10 (at most ten tiers), each with its own
-- on/off switch and percent (0..100). Unique per (profile, rank) — 1596 BONUS_TIER_INVALID in the app. Profile-scoped like
-- "BonusConfig" (no workspace column). Rows go with their profile (ON DELETE CASCADE, as "BonusConfig").
--
-- Each existing "BonusConfig" becomes its three tiers, rank 1..3, switches and percents as they are (disabled tiers too, so
-- the screen shows what the owner had). "BonusConfig" itself is kept untouched for rollback and dropped by a later
-- cleanup migration. Deterministic ids (md5 of profile + rank).
--
-- The percent range is a CHECK added after the copy: validated when every copied value is within 0..100 (the API has
-- always enforced it), otherwise added NOT VALID with a WARNING — a legacy value is never silently changed.

CREATE TABLE "BonusTier" (
    id          text                           NOT NULL PRIMARY KEY,
    "profileId" text                           NOT NULL
        CONSTRAINT "BonusTier_profileId_fkey" REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    rank        integer                        NOT NULL
        CONSTRAINT "BonusTier_rank_check" CHECK (rank BETWEEN 1 AND 10),
    enabled     boolean                        NOT NULL DEFAULT true,
    percent     numeric(65, 30)                NOT NULL DEFAULT 0,
    "createdAt" timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX "BonusTier_profileId_rank_key" ON "BonusTier" USING btree ("profileId", rank);

INSERT INTO "BonusTier" (id, "profileId", rank, enabled, percent, "createdAt", "updatedAt")
SELECT md5('BonusTier:' || b."profileId" || ':' || tier.rank)::uuid::text,
       b."profileId",
       tier.rank,
       tier.enabled,
       tier.percent,
       b."createdAt",
       b."updatedAt"
  FROM "BonusConfig" b
 CROSS JOIN LATERAL (VALUES (1, b."top1Enabled", b."top1Percent"),
                            (2, b."top2Enabled", b."top2Percent"),
                            (3, b."top3Enabled", b."top3Percent")) AS tier(rank, enabled, percent);

DO $$
DECLARE
    out_of_range integer;
BEGIN
    SELECT count(*) INTO out_of_range FROM "BonusTier" WHERE percent < 0 OR percent > 100;
    IF out_of_range = 0 THEN
        ALTER TABLE "BonusTier" ADD CONSTRAINT "BonusTier_percent_check" CHECK (percent >= 0 AND percent <= 100);
    ELSE
        ALTER TABLE "BonusTier" ADD CONSTRAINT "BonusTier_percent_check" CHECK (percent >= 0 AND percent <= 100) NOT VALID;
        RAISE WARNING 'V83: % copied bonus tier(s) have a percent outside 0..100; "BonusTier_percent_check" was added NOT VALID (values kept as they were).', out_of_range;
    END IF;
END $$;
