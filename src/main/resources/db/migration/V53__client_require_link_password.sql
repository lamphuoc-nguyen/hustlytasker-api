-- VX-R08 — a brand's own rule: every link that shows this brand's work to a client needs a password.
--
-- Per-brand settings are single-purpose columns here (acceptsRequests, clientGroup, brandKind, logoUrl …) —
-- there is no settings bag on "Client" and no per-client settings table, so this follows the same shape.
--
-- What it does is request-time only: a link whose brand requires a password and has none set does not open,
-- and a password can't be cleared while the rule is on. Nothing is auto-generated and no timer is involved.

ALTER TABLE "Client"
    ADD COLUMN "requireLinkPassword" boolean NOT NULL DEFAULT false;
