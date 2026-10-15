-- Video review 2026-10-14, round R0 (SPEC.md §2.1.5): existing Workspace ADMINs (Supervisors) are not cut silently. Each
-- one gets explicit Owner-slot rows (source MIGRATION) equal to what they see today; the Owner narrows them later in the
-- Access panel ("Custom (migrated)"). OWNERs get nothing (always full); MEMBERs get nothing (the role default, own tasks,
-- equals today's own-task view).
--
--   every ADMIN                                         VIEW_WORKLOAD / VIEW_CALENDAR / VIEW_ANALYTICS = WORKSPACE
--   ADMIN who is Profile OWNER/ADMIN of the workspace's profile:
--                                                       VIEW_MONEY = WORKSPACE          (statement 2 — Q2, see below)
--                                                       EDIT_BRIEF / EDIT_LINKS / EDIT_CONTACTS = WORKSPACE
--   ADMIN who is NOT Profile OWNER/ADMIN                no money and no edit rows: they never had the D1 edits, and they
--                                                       lose money until the Owner turns it on (owner constraint, Q2).
--
-- Q2 (SPEC.md §7, default "as written"): to seed Money for EVERY current ADMIN instead, drop the "profileAdmin" condition
-- of statement 2 only. Nothing else depends on it.
--
-- No "SupervisorManagedProject" rows: the explicit WORKSPACE view rows already cover today's access.
--
-- Idempotent: a person who already has a MIGRATION_SEED change row is skipped by every statement (so a manual re-run never
-- re-creates a row the Owner later reset to the role default), and each INSERT also ignores a taken Owner slot
-- (ON CONFLICT DO NOTHING on "MemberAccessGrant_owner_slot_key"). The change rows are written last.
-- Runs in both deploy paths (cutover chain on the legacy schema, or a database at V88); trashed workspaces included.

-- 1. The three views, every ADMIN.
INSERT INTO "MemberAccessGrant" (id, "workspaceId", "userId", permission, mode, source)
SELECT gen_random_uuid()::text, m."workspaceId", m."userId", p.permission, 'WORKSPACE', 'MIGRATION'
FROM "WorkspaceMember" m
CROSS JOIN (VALUES ('VIEW_WORKLOAD'), ('VIEW_CALENDAR'), ('VIEW_ANALYTICS')) AS p(permission)
WHERE m.role = 'ADMIN'
  AND NOT EXISTS (SELECT 1 FROM "MemberAccessChange" c
                  WHERE c.kind = 'MIGRATION_SEED' AND c."workspaceId" = m."workspaceId" AND c."targetUserId" = m."userId")
ON CONFLICT DO NOTHING;

-- 2. Money (Q2): only where the Profile role grants it today.
INSERT INTO "MemberAccessGrant" (id, "workspaceId", "userId", permission, mode, source)
SELECT gen_random_uuid()::text, m."workspaceId", m."userId", 'VIEW_MONEY', 'WORKSPACE', 'MIGRATION'
FROM "WorkspaceMember" m
WHERE m.role = 'ADMIN'
  AND EXISTS (SELECT 1 FROM "Workspace" w JOIN "ProfileAccess" pa ON pa."profileId" = w."profileId"
              WHERE w.id = m."workspaceId" AND pa."userId" = m."userId" AND pa.role::text IN ('OWNER', 'ADMIN'))
  AND NOT EXISTS (SELECT 1 FROM "MemberAccessChange" c
                  WHERE c.kind = 'MIGRATION_SEED' AND c."workspaceId" = m."workspaceId" AND c."targetUserId" = m."userId")
ON CONFLICT DO NOTHING;

-- 3. The D1 edits: today Brief / Links / Client contacts writes need Workspace ADMIN + Profile OWNER/ADMIN.
INSERT INTO "MemberAccessGrant" (id, "workspaceId", "userId", permission, mode, source)
SELECT gen_random_uuid()::text, m."workspaceId", m."userId", p.permission, 'WORKSPACE', 'MIGRATION'
FROM "WorkspaceMember" m
CROSS JOIN (VALUES ('EDIT_BRIEF'), ('EDIT_LINKS'), ('EDIT_CONTACTS')) AS p(permission)
WHERE m.role = 'ADMIN'
  AND EXISTS (SELECT 1 FROM "Workspace" w JOIN "ProfileAccess" pa ON pa."profileId" = w."profileId"
              WHERE w.id = m."workspaceId" AND pa."userId" = m."userId" AND pa.role::text IN ('OWNER', 'ADMIN'))
  AND NOT EXISTS (SELECT 1 FROM "MemberAccessChange" c
                  WHERE c.kind = 'MIGRATION_SEED' AND c."workspaceId" = m."workspaceId" AND c."targetUserId" = m."userId")
ON CONFLICT DO NOTHING;

-- 4. One MIGRATION_SEED change row per seeded person, with what they got.
INSERT INTO "MemberAccessChange" (id, "workspaceId", "actorUserId", "targetUserId", kind, "before", "after")
SELECT gen_random_uuid()::text, m."workspaceId", NULL, m."userId", 'MIGRATION_SEED', NULL,
       (SELECT jsonb_object_agg(g.permission, g.mode ORDER BY g.permission)
        FROM "MemberAccessGrant" g
        WHERE g."workspaceId" = m."workspaceId" AND g."userId" = m."userId" AND g.source = 'MIGRATION')
FROM "WorkspaceMember" m
WHERE m.role = 'ADMIN'
  AND NOT EXISTS (SELECT 1 FROM "MemberAccessChange" c
                  WHERE c.kind = 'MIGRATION_SEED' AND c."workspaceId" = m."workspaceId" AND c."targetUserId" = m."userId");
