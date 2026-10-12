-- QA R1 VQ-08 + VQ-09 — a sign-in ("session family") that logout can end and that cannot be refreshed forever.
--
-- Every refresh rotates the refresh token into a NEW "Session" row (the old one is revoked; reuse of an old token is how theft
-- is detected), so a row is one link of a chain, not the sign-in itself. Three columns describe the chain, copied unchanged onto
-- every row rotation creates from it:
--   "familyId"          — one opaque id per real sign-in. The access token carries it as the claim "sid"; the JWT filter accepts a
--                         token only while its family still has a live row, so logout (which revokes the family) ends the copied
--                         access tokens of that sign-in at once (VQ-08). Rotation keeps one live row per family, so a refresh
--                         does not cut off requests still in flight with the previous access token.
--   "authenticatedAt"   — when the person really signed in (password, Google, or — for an impersonation — the admin's own sign-in).
--   "absoluteExpiresAt" — the hard end of the sign-in: authenticatedAt + app.jwt.absolute-session-days (30 by default); for an
--                         impersonation, its own original expiry. "expiresAt" keeps sliding 7 days per refresh but is clipped to
--                         this, and refresh is refused once it is reached (VQ-09).
--
-- Rows written before this migration keep NULL in all three (no backfill): the app treats their "createdAt" as the sign-in time
-- (so they end at most 30 days after it), gives them a family when they are next refreshed, and accepts the "sid"-less access
-- tokens minted before the deploy only until their own 15-minute expiry.
--
-- Lock footprint: nullable columns with no default are metadata-only changes; the partial index build is one pass over the
-- live rows of "Session".
ALTER TABLE "Session" ADD COLUMN "familyId" text;
ALTER TABLE "Session" ADD COLUMN "authenticatedAt" timestamp(3) without time zone;
ALTER TABLE "Session" ADD COLUMN "absoluteExpiresAt" timestamp(3) without time zone;

-- The JWT filter's per-request question: "does this family still have a live row?" (plus logout's revoke-the-family update).
CREATE INDEX "Session_familyId_live_idx" ON "Session" USING btree ("familyId")
    WHERE "revokedAt" IS NULL AND "familyId" IS NOT NULL;

-- Rollback (manual): DROP INDEX "Session_familyId_live_idx";
-- ALTER TABLE "Session" DROP COLUMN "absoluteExpiresAt", DROP COLUMN "authenticatedAt", DROP COLUMN "familyId";
