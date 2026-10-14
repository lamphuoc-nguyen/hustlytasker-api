-- Payroll period, round E2 (owner answer of 2026-10-14 to QA-OUTPUT/BAO-CAO-KY-LUONG.md §8 new question 1): the Monthly
-- rank (Reports & Analytics › "Monthly rank") does NOT count adjustments by default, and a switch in the workspace's
-- settings turns them on. "monthlyRankCountsAdjustments" is that switch, one per workspace, OFF by default:
--   - off: each editor is ranked by the pay of their completed tasks in the period's snapshot (the order the Lock's bonus
--     tiers use);
--   - on: each editor's adjustments in the period (positive or negative) are added before ranking, and editors who have only
--     adjustments are listed too.
-- It changes how the ranking is shown only: bonuses already given at Lock are never recomputed, and no pay changes.
--
-- Kept with the other workspace settings ("WorkspaceSettings", V33): the same screen, the same rule (workspace OWNER/ADMIN
-- change it, any member reads it, plan write lock) and the same admin-log row per change. A workspace without a settings row
-- reads the column default (off) — WorkspaceSettings.defaults in the app.
--
-- Runs in both deploy paths: inside the cutover chain (V2..V87 on the legacy Prisma schema, first boot with the Flyway
-- baseline; "WorkspaceSettings" exists from V33) and on a database already at V86. IF NOT EXISTS, so a second run passes.
-- Metadata only: a NOT NULL column with a constant default rewrites no row and fires no trigger.
ALTER TABLE "WorkspaceSettings"
    ADD COLUMN IF NOT EXISTS "monthlyRankCountsAdjustments" boolean NOT NULL DEFAULT false;
