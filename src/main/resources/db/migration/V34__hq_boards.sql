-- Velox HQ ("Headquarters", VX-D21): the agency's internal boards — SOPs, onboarding playbooks, weekly operations —
-- kept apart from client deliverables. They belong to the agency (Profile), not to a workspace: workspaces are the
-- agency's periods, and how the agency works outlives any one of them. Team only; clients never see HQ.
-- A board's contents (stages / items) come with their own design; this migration is the list and its folders.

CREATE TABLE "HqFolder" (
    id            text PRIMARY KEY,
    "profileId"   text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    name          text      NOT NULL,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Two folders named alike are ambiguous in a picker — case-insensitive unique per agency.
CREATE UNIQUE INDEX "HqFolder_profileId_name_key" ON "HqFolder" ("profileId", lower(name));

CREATE TABLE "HqBoard" (
    id            text PRIMARY KEY,
    "profileId"   text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    -- Deleting a folder un-files its boards, never deletes them.
    "folderId"    text REFERENCES "HqFolder" (id) ON DELETE SET NULL,
    name          text      NOT NULL,
    description   text,
    "createdById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "HqBoard_profileId_idx" ON "HqBoard" ("profileId");
