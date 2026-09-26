-- VX-R02 — Delivery download policy.
--
-- One agency-wide rule for whether a client may download a deliverable, plus the per-task grant the
-- MANUAL rule needs. Until now `ShareLink.allowDownload` (default false) was the only switch and no UI
-- ever wrote it, so client downloads were off everywhere; the policy is what decides from here on for a
-- task's client link and for the client portal. Staff-made links (Files page, no task) keep their own flags.
--
-- AFTER_APPROVAL is the default, matching the wireframe: a client may download work they have approved.

ALTER TABLE "WorkspaceSettings"
    ADD COLUMN "clientDownloadPolicy" text NOT NULL DEFAULT 'AFTER_APPROVAL';

ALTER TABLE "WorkspaceSettings"
    ADD CONSTRAINT "WorkspaceSettings_clientDownloadPolicy_check"
        CHECK ("clientDownloadPolicy" IN ('ALWAYS', 'AFTER_APPROVAL', 'MANUAL'));

-- The MANUAL rule's grant: the team opens downloads for one task. Who and when are kept so the review page
-- can say it, and so revoking is an ordinary update rather than a silent flag flip.
ALTER TABLE "Task"
    ADD COLUMN "clientDownloadGranted" boolean NOT NULL DEFAULT false,
    ADD COLUMN "clientDownloadGrantedAt" timestamp,
    ADD COLUMN "clientDownloadGrantedById" text;

-- VX-R02 — the view a person lands on in a project (list / board / folders). A personal preference, so it gets its
-- own row per account rather than riding on "UserDashboardLayout", where a missing row already means something else
-- ("this account never arranged its widgets", which is not the same as "no view preference").
CREATE TABLE IF NOT EXISTS "UserPreference" (
    "userId"             text PRIMARY KEY REFERENCES "User" (id) ON DELETE CASCADE,
    "defaultProjectView" text,
    "createdAt"          timestamp NOT NULL DEFAULT now(),
    "updatedAt"          timestamp NOT NULL DEFAULT now(),
    CONSTRAINT "UserPreference_defaultProjectView_check"
        CHECK ("defaultProjectView" IS NULL OR "defaultProjectView" IN ('list', 'kanban', 'folders'))
);
