-- Velox "Share project" (VX-D28): a portal link can belong to one invited guest.
--
-- NULL = the project's general link ("anyone with the link"); an email = that guest's own link, sent to them by
-- email and revoked on its own ("remove guest"). Role and expiry already live on the row (allowVideoComments,
-- canApprove, expiresAt) — Viewer / Commenter / Approver is a reading of those two flags.
ALTER TABLE "ClientShareLink" ADD COLUMN "guestEmail" text;
