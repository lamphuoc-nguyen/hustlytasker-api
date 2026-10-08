-- Velox HQ item page (VX-D23): an item's document, details (due date, custom fields), files, comments and history.
--
-- "Unannounced changes": saving the document never notifies anyone — the editor saves as they go, and only
-- "Notify team" (announcedAt) tells the people involved. documentUpdatedAt > announcedAt is the unannounced state.
ALTER TABLE "HqItem"
    ADD COLUMN document              text,
    -- Compare-and-set for the autosaving editor: two people typing in one document can't silently overwrite.
    ADD COLUMN "documentVersion"     integer NOT NULL DEFAULT 0,
    ADD COLUMN "documentUpdatedAt"   timestamp,
    ADD COLUMN "documentUpdatedById" text,
    ADD COLUMN "announcedAt"         timestamp,
    ADD COLUMN "announcedById"       text,
    ADD COLUMN "dueDate"             date,
    -- "Add field": the team's own label/value pairs, e.g. [{"label":"Owner team","value":"Post"}].
    ADD COLUMN fields                jsonb;

CREATE TABLE "HqItemComment" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "itemId"    text      NOT NULL REFERENCES "HqItem" (id) ON DELETE CASCADE,
    "authorId"  text,
    body        text      NOT NULL,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX "HqItemComment_itemId_idx" ON "HqItemComment" ("itemId");

-- What happened to an item, newest first on the History tab. `detail` is display text (a stage or file name).
CREATE TABLE "HqItemActivity" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "itemId"    text      NOT NULL REFERENCES "HqItem" (id) ON DELETE CASCADE,
    "actorId"   text,
    kind        text      NOT NULL,
    detail      text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX "HqItemActivity_itemId_idx" ON "HqItemActivity" ("itemId");

-- Files on an item, stored in R2 like review media. PENDING until the browser's upload is confirmed; only READY rows
-- are listed and counted towards the agency's storage.
CREATE TABLE "HqItemFile" (
    id             text PRIMARY KEY,
    "profileId"    text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    "itemId"       text      NOT NULL REFERENCES "HqItem" (id) ON DELETE CASCADE,
    "fileName"     text      NOT NULL,
    "contentType"  text,
    "sizeBytes"    bigint    NOT NULL DEFAULT 0,
    "r2Key"        text      NOT NULL,
    status         text      NOT NULL DEFAULT 'PENDING',
    "uploadedById" text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX "HqItemFile_itemId_idx" ON "HqItemFile" ("itemId");
CREATE INDEX "HqItemFile_profileId_ready_idx" ON "HqItemFile" ("profileId") WHERE status = 'READY';
