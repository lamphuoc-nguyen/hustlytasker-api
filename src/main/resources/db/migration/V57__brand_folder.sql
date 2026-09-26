-- VX-NAV-FOLDER-CREATE / VX-NAV-FOLDER-SAVED — brand folders: the headings brands are grouped under in the tree.
--
-- WHAT THIS REPLACES: "Client"."clientGroup", an enum with exactly two values (RETAINER, ONE_OFF) rendered as the
-- fixed headings "Retainer clients" and "One-off projects". An agency that files its brands another way — by market,
-- by team, by retainer size — had no way to say so, and an empty heading could not exist at all because the heading
-- WAS a value on the client.
--
-- WHY A TABLE, not a free-text column: a folder has to exist before anything is in it (you make it, then drag brands
-- in), it has to be renamable without touching every client under it, and the tree needs a stable order. None of the
-- three is expressible as a string repeated on each row.
--
-- SCOPE: the profile (the agency), like "Client" itself — brands are profile-scoped, so their folders are too.
CREATE TABLE "BrandFolder" (
    id          text PRIMARY KEY,
    "profileId" text      NOT NULL,
    name        text      NOT NULL,
    -- Ascending; the tree shows folders in this order, then brands with no folder.
    position    integer   NOT NULL DEFAULT 0,
    "createdById" text,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Two folders with the same name in one sidebar are a guessing game — case-insensitive unique per agency.
CREATE UNIQUE INDEX "BrandFolder_profileId_name_key" ON "BrandFolder" ("profileId", lower(name));
CREATE INDEX "BrandFolder_profileId_position_idx" ON "BrandFolder" ("profileId", position);

-- A brand's folder, or NULL for one that sits at the tree's top level. ON DELETE SET NULL: deleting a folder is
-- deleting a heading, never the brands under it — they go back to the top level.
ALTER TABLE "Client"
    ADD COLUMN "brandFolderId" text REFERENCES "BrandFolder" (id) ON DELETE SET NULL;

CREATE INDEX "Client_brandFolderId_idx" ON "Client" ("brandFolderId") WHERE "brandFolderId" IS NOT NULL;

-- Carry the two old headings over, per agency, for the agencies that actually used them: same names on screen, same
-- brands under them, same order. gen_random_uuid() is pgcrypto/PG13+, already relied on elsewhere in this schema.
INSERT INTO "BrandFolder" (id, "profileId", name, position)
SELECT gen_random_uuid()::text, c."profileId", 'Retainer clients', 0
FROM "Client" c
WHERE c."clientGroup" = 'RETAINER' AND c."parentId" IS NULL
GROUP BY c."profileId";

INSERT INTO "BrandFolder" (id, "profileId", name, position)
SELECT gen_random_uuid()::text, c."profileId", 'One-off projects', 1
FROM "Client" c
WHERE c."clientGroup" = 'ONE_OFF' AND c."parentId" IS NULL
GROUP BY c."profileId";

UPDATE "Client" c
SET "brandFolderId" = f.id
FROM "BrandFolder" f
WHERE f."profileId" = c."profileId"
  AND c."parentId" IS NULL
  AND ((c."clientGroup" = 'RETAINER' AND f.name = 'Retainer clients')
    OR (c."clientGroup" = 'ONE_OFF' AND f.name = 'One-off projects'));

-- "clientGroup" is deliberately LEFT IN PLACE and no longer mapped by the application: it is the record of what the
-- rows were before this migration, readable if the mapping above ever has to be checked or redone. Nothing reads or
-- writes it from here on — the entity drops the field, so there is exactly one source of truth in the code.
COMMENT ON COLUMN "Client"."clientGroup" IS
    'Legacy (pre-V57) two-value grouping, superseded by "brandFolderId". Kept as the migration record; unmapped.';
