-- Video review 2026-10-14, round R0 (SPEC.md §2.1, decisions D1 + D6): per-person access to the Workload / Calendar /
-- Analytics views, money visibility and the D1 content edits (Brief, Links, Client contacts).
--
--   "MemberAccessDelegation"        Owner → Supervisor delegation: which keys a Supervisor may grant again, to which editors,
--                                   up to which scope. One active row per Supervisor (narrowing edits it, revoking stamps
--                                   "revokedAt"). Created first: grants reference it.
--   "MemberAccessGrant"             One decision for one (person, key). Two slots per (person, key): the Owner slot
--                                   (source OWNER_DIRECT or MIGRATION — the Owner's word, including an explicit OFF) and the
--                                   delegated slot (source DELEGATED, written by a Supervisor through a delegation). No row in
--                                   the Owner slot = "use role default". The effective scope is computed at read time
--                                   (EffectiveAccessServiceImpl), so narrowing a delegation narrows its rows at once.
--   "MemberAccessGrantProject"      The project list of a PROJECTS grant (a Client id; it covers that client's sub-clients).
--   "SupervisorManagedProject"      The projects a Supervisor manages (their role-default view scope; none = own tasks only).
--   "MemberAccessDelegationProject" / "MemberAccessDelegationEditor"   the delegation's project ceiling and editor population.
--   "MemberAccessChange"            Append-only log of who changed whose access, before/after.
--
-- Every access row hangs off the person's "WorkspaceMember" row (FK on the unique ("userId","workspaceId") index, V1), so
-- leaving or being removed from a workspace deletes that person's access with it. Client ids cascade the same way.
--
-- Runs in both deploy paths: inside the cutover chain (V2..V88 on the legacy Prisma schema; "WorkspaceMember" and
-- "Client" are baseline tables) and on a database already at V87. New tables only, IF NOT EXISTS, so a second run passes.

CREATE TABLE IF NOT EXISTS "MemberAccessDelegation" (
    id                   text PRIMARY KEY,
    "workspaceId"        text NOT NULL,
    "supervisorUserId"   text NOT NULL,
    "allowedPermissions" text[] NOT NULL,
    "maxMode"            text NOT NULL,
    "allEditors"         boolean NOT NULL DEFAULT false,
    "grantedById"        text NOT NULL,
    "createdAt"          timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"          timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "revokedAt"          timestamp,
    CONSTRAINT "MemberAccessDelegation_supervisor_fk" FOREIGN KEY ("supervisorUserId", "workspaceId")
        REFERENCES "WorkspaceMember" ("userId", "workspaceId") ON DELETE CASCADE,
    CONSTRAINT "MemberAccessDelegation_maxMode_check" CHECK ("maxMode" IN ('OWN', 'PROJECTS', 'WORKSPACE')),
    CONSTRAINT "MemberAccessDelegation_permissions_check" CHECK ("allowedPermissions" <@ ARRAY['VIEW_WORKLOAD',
        'VIEW_CALENDAR', 'VIEW_ANALYTICS', 'VIEW_MONEY', 'EDIT_BRIEF', 'EDIT_LINKS', 'EDIT_CONTACTS']::text[])
);
CREATE UNIQUE INDEX IF NOT EXISTS "MemberAccessDelegation_active_key"
    ON "MemberAccessDelegation" ("workspaceId", "supervisorUserId") WHERE "revokedAt" IS NULL;

CREATE TABLE IF NOT EXISTS "MemberAccessDelegationProject" (
    "delegationId" text NOT NULL REFERENCES "MemberAccessDelegation" (id) ON DELETE CASCADE,
    "clientId"     integer NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    PRIMARY KEY ("delegationId", "clientId")
);

CREATE TABLE IF NOT EXISTS "MemberAccessDelegationEditor" (
    "delegationId" text NOT NULL REFERENCES "MemberAccessDelegation" (id) ON DELETE CASCADE,
    "editorUserId" text NOT NULL,
    PRIMARY KEY ("delegationId", "editorUserId")
);

CREATE TABLE IF NOT EXISTS "MemberAccessGrant" (
    id             text PRIMARY KEY,
    "workspaceId"  text NOT NULL,
    "userId"       text NOT NULL,
    permission     text NOT NULL,
    mode           text NOT NULL,
    source         text NOT NULL,
    "delegationId" text REFERENCES "MemberAccessDelegation" (id) ON DELETE CASCADE,
    "grantedById"  text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "MemberAccessGrant_member_fk" FOREIGN KEY ("userId", "workspaceId")
        REFERENCES "WorkspaceMember" ("userId", "workspaceId") ON DELETE CASCADE,
    CONSTRAINT "MemberAccessGrant_permission_check" CHECK (permission IN ('VIEW_WORKLOAD', 'VIEW_CALENDAR',
        'VIEW_ANALYTICS', 'VIEW_MONEY', 'EDIT_BRIEF', 'EDIT_LINKS', 'EDIT_CONTACTS')),
    CONSTRAINT "MemberAccessGrant_mode_check" CHECK (mode IN ('OFF', 'OWN', 'PROJECTS', 'WORKSPACE')),
    CONSTRAINT "MemberAccessGrant_source_check" CHECK (source IN ('OWNER_DIRECT', 'DELEGATED', 'MIGRATION')),
    -- OWN ("only my own tasks") exists for the three views only — never for money or an edit key.
    CONSTRAINT "MemberAccessGrant_own_only_views" CHECK (mode <> 'OWN'
        OR (permission LIKE 'VIEW\_%' AND permission <> 'VIEW_MONEY')),
    CONSTRAINT "MemberAccessGrant_delegated_has_delegation" CHECK ((source = 'DELEGATED') = ("delegationId" IS NOT NULL))
);
-- One Owner-level row (OWNER_DIRECT or MIGRATION share the slot) and at most one delegated row per (person, key).
CREATE UNIQUE INDEX IF NOT EXISTS "MemberAccessGrant_owner_slot_key"
    ON "MemberAccessGrant" ("workspaceId", "userId", permission) WHERE source IN ('OWNER_DIRECT', 'MIGRATION');
CREATE UNIQUE INDEX IF NOT EXISTS "MemberAccessGrant_delegated_slot_key"
    ON "MemberAccessGrant" ("workspaceId", "userId", permission) WHERE source = 'DELEGATED';
CREATE INDEX IF NOT EXISTS "MemberAccessGrant_delegationId_idx"
    ON "MemberAccessGrant" ("delegationId") WHERE "delegationId" IS NOT NULL;

CREATE TABLE IF NOT EXISTS "MemberAccessGrantProject" (
    "grantId"  text NOT NULL REFERENCES "MemberAccessGrant" (id) ON DELETE CASCADE,
    "clientId" integer NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    PRIMARY KEY ("grantId", "clientId")
);

-- D6 "team/project được giao quản lý" → explicit projects. A missing scope never means all projects.
CREATE TABLE IF NOT EXISTS "SupervisorManagedProject" (
    "workspaceId"  text NOT NULL,
    "userId"       text NOT NULL,
    "clientId"     integer NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "assignedById" text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY ("workspaceId", "userId", "clientId"),
    CONSTRAINT "SupervisorManagedProject_member_fk" FOREIGN KEY ("userId", "workspaceId")
        REFERENCES "WorkspaceMember" ("userId", "workspaceId") ON DELETE CASCADE
);

-- Append-only: who changed whose access, before/after. No FK on purpose — the log outlives the membership.
CREATE TABLE IF NOT EXISTS "MemberAccessChange" (
    id             text PRIMARY KEY,
    "workspaceId"  text NOT NULL,
    "actorUserId"  text,
    "targetUserId" text NOT NULL,
    kind           text NOT NULL,
    "before"       jsonb,
    "after"        jsonb,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS "MemberAccessChange_target_idx"
    ON "MemberAccessChange" ("workspaceId", "targetUserId", "createdAt");
