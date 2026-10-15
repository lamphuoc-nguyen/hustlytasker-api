-- Video review 2026-10-14, round R3 (SPEC.md §2.2 + owner answer Q1 = C, V01 Brief autosave).
--
-- A project's Brief becomes PER WORKSPACE: each workspace of the agency that uses a project (a Profile-scoped "Client")
-- keeps its own copy, so an edit in W1 never changes what W2 sees. The row also carries the brief's REVISION, the
-- compare-and-set target of autosave (SPEC.md §2.2, moved here from "Client"."briefRevision" because the brief no longer
-- lives on "Client"):
--
--   PUT .../brief {brief, baseRevision}
--     baseRevision = 0 and no row yet  -> INSERT ... revision 1        (ON CONFLICT DO NOTHING: two first saves, one wins)
--     otherwise                        -> UPDATE ... SET revision = revision + 1 WHERE revision = baseRevision
--     zero rows                        -> 1616 BRIEF_REVISION_CONFLICT with the current brief: a stale save never
--                                         overwrites newer content.
--
-- No row = no brief (revision 0). There is NO fallback to "Client".brief once a workspace reads this table: the legacy
-- column stays untouched as the read-only source of the V91 conversion and of the restore procedure.
--
-- "legacyClientId" / "convertedAt": set only on rows the V91 conversion copied from "Client".brief (provenance and
-- reconciliation; never read as content).
--
-- Runs in both deploy paths (cutover chain on the legacy schema, or a database already at V89): new table only,
-- IF NOT EXISTS, so a second run passes.

CREATE TABLE IF NOT EXISTS "ProjectWorkspaceBrief" (
    "clientId"       integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "workspaceId"    text      NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "profileId"      text      NOT NULL,
    content          text,
    revision         bigint    NOT NULL DEFAULT 0,
    "updatedAt"      timestamp,
    "updatedById"    text,
    "legacyClientId" integer,
    "convertedAt"    timestamp,
    "createdAt"      timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "ProjectWorkspaceBrief_pkey" PRIMARY KEY ("clientId", "workspaceId"),
    CONSTRAINT "ProjectWorkspaceBrief_revision_check" CHECK (revision >= 0)
);

CREATE INDEX IF NOT EXISTS "ProjectWorkspaceBrief_workspaceId_idx" ON "ProjectWorkspaceBrief" ("workspaceId");
