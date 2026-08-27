-- F08 A8/A9 (2026-08-25) — two additions the guest `/r/` flow needs that no prior feature created.
--
-- A9: ShareLink.clientId. The class diagram's `createLinkClientGuestSession(share)` implies a share
-- link that already knows its client (auto-creating a guest session with no identity prompt), but
-- `ShareLink` had no column for it — `ClientShareLink` (V1 baseline) is a different mechanism, the F15
-- client-portal token, not `/r/{slug}`. Nullable: most ShareLink rows (F07's CLIENT_BOARD links today)
-- have no client attached and never will.
ALTER TABLE "ShareLink" ADD COLUMN "clientId" integer;
ALTER TABLE "ShareLink" ADD CONSTRAINT "ShareLink_clientId_fkey" FOREIGN KEY ("clientId")
    REFERENCES "Client" (id) ON UPDATE CASCADE ON DELETE SET NULL;

-- A8: where "this browser already unlocked this password-protected share link" lives. There is no
-- unlock table in the legacy schema (the Next.js app used a signed JWT cookie, nothing stored). A2/A3
-- chose an opaque bearer token for the guest session specifically so it can be revoked via a stored
-- hash — this table keeps that same shape for the unlock proof instead of quietly falling back to a
-- stateless JWT for this one case. `GuestSession` cannot double as unlock state: its `name`/`email`
-- columns are NOT NULL, and unlocking happens before identity is known.
CREATE TABLE "ShareLinkUnlock"
(
    id           text                                    NOT NULL,
    "shareLinkId" text                                    NOT NULL,
    "tokenHash"  text                                    NOT NULL,
    "expiresAt"  timestamp(3) without time zone           NOT NULL,
    "createdAt"  timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "ShareLinkUnlock_pkey" PRIMARY KEY (id),
    CONSTRAINT "ShareLinkUnlock_shareLinkId_fkey" FOREIGN KEY ("shareLinkId")
        REFERENCES "ShareLink" (id) ON UPDATE CASCADE ON DELETE CASCADE
);

CREATE UNIQUE INDEX "ShareLinkUnlock_tokenHash_key" ON "ShareLinkUnlock" USING btree ("tokenHash");
CREATE INDEX "ShareLinkUnlock_shareLinkId_idx" ON "ShareLinkUnlock" USING btree ("shareLinkId");
-- Janitor-friendly: a future cleanup of expired unlock rows scans this the same way F06's janitors
-- scan UploadSession.expiresAt.
CREATE INDEX "ShareLinkUnlock_expiresAt_idx" ON "ShareLinkUnlock" USING btree ("expiresAt");
