-- Velox project page, "+ New page": extra cards a team adds to a project beside Brief, Raw files and Links —
-- a DOCUMENT (rich-text page: a script, guidelines, a shot list) or LINKS (a titled list of URLs).
-- A project is a Client row for now (a campaign is a sub-client), so pages hang off "Client" and go with it.
-- "profileId" is copied from the client so the row sits on the profile tenant axis like "Client" itself.
-- "content" is the page's HTML for a DOCUMENT, and a JSON array of {"label","url"} for LINKS.
-- "section" is the group the card sits under on the project: PRODUCTION or MANAGEMENT.
CREATE TABLE "ClientPage" (
    id            text PRIMARY KEY,
    "clientId"    integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "profileId"   text      NOT NULL,
    kind          text      NOT NULL CONSTRAINT "ClientPage_kind_check" CHECK (kind IN ('DOCUMENT', 'LINKS')),
    section       text      NOT NULL DEFAULT 'MANAGEMENT'
                            CONSTRAINT "ClientPage_section_check" CHECK (section IN ('PRODUCTION', 'MANAGEMENT')),
    title         text      NOT NULL,
    content       text      NOT NULL DEFAULT '',
    "createdById" text,
    "updatedById" text,
    "createdAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "ClientPage_clientId_idx" ON "ClientPage" ("clientId");
