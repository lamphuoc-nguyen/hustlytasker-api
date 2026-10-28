-- Video review 2026-10-14, round R3 — owner answer Q1 = C: a project's Brief, Links and Client contacts become PER
-- WORKSPACE. Before this, one shared row set per Profile-scoped "Client" was shown by every workspace of the agency, so an
-- edit made in W1 changed W2 as well. From here on each (project, workspace) pair owns its content, and edit rights (D1,
-- EDIT_BRIEF / EDIT_LINKS / EDIT_CONTACTS, V88) and the audit apply per workspace.
--
-- WHERE THE CONTENT LIVES NOW
--   Brief     "ProjectWorkspaceBrief" (V90)                  one row per (clientId, workspaceId), with a CAS revision
--   Links     "ProjectWorkspaceLink"  (this file)            rows per (clientId, workspaceId)
--   Contacts  "ClientContact" + "workspaceId" (this file)    rows per (brand clientId, workspaceId). The contact table is
--             kept (not a new table) because invites, personal-link sessions, unsubscribe tokens, opt-outs and the client
--             message directory all hang off "ClientContact".id; a parallel table would fork all of that.
--   Legacy    "Client".brief, "ClientLink", and "ClientContact" rows with "workspaceId" IS NULL are the ORIGINAL SHARED
--             ROWS. They are never updated or deleted by this file, and the application no longer reads them as content
--             (no fallback): they stay as the read-only source for reconciliation and for project_content_restore().
--             Existing personal-link invites keep pointing at the original contact rows, so every invite and portal link
--             keeps exactly the audience and scope it had (crm TaskBrandScope admits a shared row in any workspace, a
--             workspace copy only in its own workspace).
--
-- WHICH WORKSPACES GET A COPY (the precise rule)
--   Today every OWNER/ADMIN of every workspace of the agency reads every project of the agency (crm EditorClientScope:
--   admins see the whole profile tree; editors see the subset with their tasks). So the content is "shown" by EVERY
--   workspace whose "profileId" equals the project's "profileId" — whatever its status (ACTIVE or SUSPENDED) and including
--   a workspace in the 30-day trash ("deletedAt" set, restorable). A narrower rule (workspaces with tasks or folders on the
--   project) would make the content vanish from workspaces whose admins can open the project today, so it is not used.
--   Copied: Briefs that are not NULL, every "ClientLink" row, every shared "ClientContact" row (archived ones too, still
--   archived — they show under "Show archived").
--
-- WHAT A CONTACT COPY CARRIES
--   Contact details only: name, email, phone, project scope, note, archived state, and the email opt-out (the source's stamp, or the profile's
--   "ClientEmailOptOut" record). Channel toggles are OFF; Slack secrets are not copied. A NEW unsubscribe token is generated (never copied). No invite, invite session, guest
--   session, share-link unlock, message delivery or notification row is created, and nothing is sent.
--
-- IDEMPOTENCY
--   Every copy is keyed by (source id, workspace): partial unique indexes on ("legacyLinkId","workspaceId") and
--   ("legacyContactId","workspaceId"), primary key ("clientId","workspaceId") for briefs; inserts are ON CONFLICT DO
--   NOTHING. On top of that the one-time conversion runs only while the "ProjectContentConversionRun" marker 'V91' is
--   absent, so re-running this file never re-creates a copy a workspace has since deleted. Every statement here is
--   IF NOT EXISTS / CREATE OR REPLACE, so the file can run twice in both deploy paths (cutover chain or a DB at V89/V90).
--
-- INVENTORY
--   "ProjectContentInventory" holds a BEFORE row per project with shared content (workspaceId NULL = the shared source)
--   and an AFTER row per (project, workspace): counts plus hashes (no PII bodies — every contact is hashed). For a correct
--   conversion every AFTER row's hashes equal its project's BEFORE row.
--
-- RESTORE: SELECT * FROM project_content_restore(workspaceId | NULL, clientId | NULL, 'MISSING_ONLY' | 'MISSING_OR_EMPTY',
--   apply boolean). See the function's comment and claude-impl/wave2-r3-restore.md.

-- 1) Links per workspace -----------------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS "ProjectWorkspaceLink" (
    id             text      PRIMARY KEY,
    "clientId"     integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "workspaceId"  text      NOT NULL REFERENCES "Workspace" (id) ON DELETE CASCADE,
    "profileId"    text      NOT NULL,
    url            text      NOT NULL,
    label          text      NOT NULL,
    access         text      NOT NULL DEFAULT 'VIEW',
    "createdById"  text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "legacyLinkId" text,
    "convertedAt"  timestamp,
    CONSTRAINT "ProjectWorkspaceLink_access_check" CHECK (access IN ('VIEW', 'EDIT'))
);

CREATE INDEX IF NOT EXISTS "ProjectWorkspaceLink_workspace_client_idx"
    ON "ProjectWorkspaceLink" ("workspaceId", "clientId", "createdAt");
CREATE UNIQUE INDEX IF NOT EXISTS "ProjectWorkspaceLink_legacy_workspace_key"
    ON "ProjectWorkspaceLink" ("legacyLinkId", "workspaceId") WHERE "legacyLinkId" IS NOT NULL;

-- 2) Contacts per workspace (same table; NULL "workspaceId" = an original shared row) -----------------------------------
ALTER TABLE "ClientContact"
    ADD COLUMN IF NOT EXISTS "workspaceId" text REFERENCES "Workspace" (id) ON DELETE CASCADE,
    ADD COLUMN IF NOT EXISTS "legacyContactId" text,
    ADD COLUMN IF NOT EXISTS "convertedAt" timestamp;

CREATE INDEX IF NOT EXISTS "ClientContact_workspace_client_idx"
    ON "ClientContact" ("workspaceId", "clientId") WHERE "workspaceId" IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS "ClientContact_legacy_workspace_key"
    ON "ClientContact" ("legacyContactId", "workspaceId") WHERE "legacyContactId" IS NOT NULL;

-- 3) Bookkeeping ----------------------------------------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS "ProjectContentConversionRun" (
    key         text      PRIMARY KEY,
    "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS "ProjectContentInventory" (
    id                 text      PRIMARY KEY,
    "runKey"           text      NOT NULL,
    phase              text      NOT NULL,
    "profileId"        text,
    "clientId"         integer   NOT NULL,
    "workspaceId"      text,
    "briefPresent"     boolean   NOT NULL,
    "briefHash"        text,
    links              integer   NOT NULL,
    "linksHash"        text      NOT NULL,
    contacts           integer   NOT NULL,
    "contactsArchived" integer   NOT NULL,
    "contactsOptedOut" integer   NOT NULL,
    "contactsHash"     text      NOT NULL,
    "createdAt"        timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS "ProjectContentInventory_run_phase_client_ws_key"
    ON "ProjectContentInventory" ("runKey", phase, "clientId", (COALESCE("workspaceId", '')));

-- 4) The keyed copy: shared originals -> each workspace of the agency. Inserts only what is MISSING for its
--    (source id, workspace) key; never updates or deletes anything except, in mode MISSING_OR_EMPTY, a workspace brief
--    whose content is NULL (filled from the original, revision + 1). A workspace brief that differs from the original is
--    reported KEPT_DIFFERENT and left alone. p_apply = false is a dry run (counts only).
CREATE OR REPLACE FUNCTION project_content_copy(p_workspace_id text, p_client_id integer, p_brief_mode text,
                                                p_apply boolean)
    RETURNS TABLE (item_section text, item_outcome text, item_count bigint)
    LANGUAGE plpgsql
AS
$fn$
DECLARE
    v_now       timestamp := LOCALTIMESTAMP;
    r           record;
    v_content   text;
    v_count     integer;
    v_brief_ins bigint    := 0;
    v_brief_fil bigint    := 0;
    v_brief_eq  bigint    := 0;
    v_brief_dif bigint    := 0;
    v_link_ins  bigint    := 0;
    v_link_kept bigint    := 0;
    v_link_lim  bigint    := 0;
    v_cont_ins  bigint    := 0;
    v_cont_kept bigint    := 0;
BEGIN
    IF p_brief_mode IS NULL OR p_brief_mode NOT IN ('MISSING_ONLY', 'MISSING_OR_EMPTY') THEN
        RAISE EXCEPTION 'project_content_copy: p_brief_mode must be MISSING_ONLY or MISSING_OR_EMPTY, got %', p_brief_mode;
    END IF;

    -- Brief
    FOR r IN SELECT c.id AS client_id, c."profileId" AS profile_id, c.brief AS brief,
                    c."briefUpdatedAt" AS updated_at, c."briefUpdatedById" AS updated_by, w.id AS workspace_id
               FROM "Client" c
               JOIN "Workspace" w ON w."profileId" = c."profileId"
              WHERE c.brief IS NOT NULL
                AND (p_client_id IS NULL OR c.id = p_client_id)
                AND (p_workspace_id IS NULL OR w.id = p_workspace_id)
              ORDER BY c.id, w.id
        LOOP
            SELECT b.content INTO v_content
              FROM "ProjectWorkspaceBrief" b
             WHERE b."clientId" = r.client_id AND b."workspaceId" = r.workspace_id;
            IF NOT FOUND THEN
                IF p_apply THEN
                    INSERT INTO "ProjectWorkspaceBrief" ("clientId", "workspaceId", "profileId", content, revision,
                                                         "updatedAt", "updatedById", "legacyClientId", "convertedAt")
                    VALUES (r.client_id, r.workspace_id, r.profile_id, r.brief, 1, COALESCE(r.updated_at, v_now),
                            r.updated_by, r.client_id, v_now)
                    ON CONFLICT ("clientId", "workspaceId") DO NOTHING;
                END IF;
                v_brief_ins := v_brief_ins + 1;
            ELSIF v_content IS NULL AND p_brief_mode = 'MISSING_OR_EMPTY' THEN
                IF p_apply THEN
                    UPDATE "ProjectWorkspaceBrief"
                       SET content = r.brief, revision = revision + 1, "updatedAt" = v_now, "updatedById" = NULL,
                           "legacyClientId" = r.client_id, "convertedAt" = v_now
                     WHERE "clientId" = r.client_id AND "workspaceId" = r.workspace_id AND content IS NULL;
                END IF;
                v_brief_fil := v_brief_fil + 1;
            ELSIF v_content IS NOT DISTINCT FROM r.brief THEN
                v_brief_eq := v_brief_eq + 1;
            ELSE
                v_brief_dif := v_brief_dif + 1;
            END IF;
        END LOOP;

    -- Links: preserve every source row, including legacy data above the current 50-link creation limit.
    FOR r IN SELECT l.*, w.id AS workspace_id
               FROM "ClientLink" l
               JOIN "Workspace" w ON w."profileId" = l."profileId"
              WHERE (p_client_id IS NULL OR l."clientId" = p_client_id)
                AND (p_workspace_id IS NULL OR w.id = p_workspace_id)
              ORDER BY l."clientId", w.id, l."createdAt", l.id
        LOOP
            IF EXISTS (SELECT 1 FROM "ProjectWorkspaceLink" x
                        WHERE x."legacyLinkId" = r.id AND x."workspaceId" = r.workspace_id) THEN
                v_link_kept := v_link_kept + 1;
                CONTINUE;
            END IF;
            IF p_apply THEN
                INSERT INTO "ProjectWorkspaceLink" (id, "clientId", "workspaceId", "profileId", url, label, access,
                                                    "createdById", "createdAt", "updatedAt", "legacyLinkId", "convertedAt")
                VALUES (gen_random_uuid()::text, r."clientId", r.workspace_id, r."profileId", r.url, r.label, r.access,
                        r."createdById", r."createdAt", r."updatedAt", r.id, v_now)
                ON CONFLICT ("legacyLinkId", "workspaceId") WHERE "legacyLinkId" IS NOT NULL DO NOTHING;
            END IF;
            v_link_ins := v_link_ins + 1;
        END LOOP;

    -- Contacts (details only; a fresh unsubscribe token; the address's opt-out carried over)
    FOR r IN SELECT k.*, w.id AS workspace_id,
                    (SELECT o."createdAt" FROM "ClientEmailOptOut" o
                      WHERE o."profileId" = k."profileId" AND o.email = k.email) AS opted_out_at
               FROM "ClientContact" k
               JOIN "Workspace" w ON w."profileId" = k."profileId"
              WHERE k."workspaceId" IS NULL
                AND k."legacyContactId" IS NULL
                AND (p_client_id IS NULL OR k."clientId" = p_client_id OR k."projectId" = p_client_id)
                AND (p_workspace_id IS NULL OR w.id = p_workspace_id)
              ORDER BY k."clientId", w.id, k."createdAt", k.id
        LOOP
            IF EXISTS (SELECT 1 FROM "ClientContact" x
                        WHERE x."legacyContactId" = r.id AND x."workspaceId" = r.workspace_id) THEN
                v_cont_kept := v_cont_kept + 1;
                CONTINUE;
            END IF;
            IF p_apply THEN
                INSERT INTO "ClientContact" (id, "profileId", "clientId", "projectId", name, email, "phoneE164",
                                             "slackWebhookEncrypted", "slackWebhookLast4", "emailEnabled",
                                             "whatsappEnabled", "slackEnabled", note, "emailUnsubscribeToken",
                                             "emailUnsubscribedAt", "createdById", "createdAt", "updatedAt",
                                             "archivedAt", "workspaceId", "legacyContactId", "convertedAt")
                VALUES (gen_random_uuid()::text, r."profileId", r."clientId", r."projectId", r.name, r.email,
                        r."phoneE164", NULL, NULL, false,
                        false, false, r.note,
                        replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', ''),
                        COALESCE(r."emailUnsubscribedAt", r.opted_out_at), r."createdById", r."createdAt",
                        r."updatedAt", r."archivedAt", r.workspace_id, r.id, v_now)
                ON CONFLICT ("legacyContactId", "workspaceId") WHERE "legacyContactId" IS NOT NULL DO NOTHING;
            END IF;
            v_cont_ins := v_cont_ins + 1;
        END LOOP;

    item_section := 'BRIEF';   item_outcome := CASE WHEN p_apply THEN 'INSERTED' ELSE 'WOULD_INSERT' END;
    item_count := v_brief_ins; RETURN NEXT;
    item_section := 'BRIEF';   item_outcome := CASE WHEN p_apply THEN 'FILLED_EMPTY' ELSE 'WOULD_FILL_EMPTY' END;
    item_count := v_brief_fil; RETURN NEXT;
    item_section := 'BRIEF';   item_outcome := 'UNCHANGED';      item_count := v_brief_eq;  RETURN NEXT;
    item_section := 'BRIEF';   item_outcome := 'KEPT_DIFFERENT'; item_count := v_brief_dif; RETURN NEXT;
    item_section := 'LINK';    item_outcome := CASE WHEN p_apply THEN 'INSERTED' ELSE 'WOULD_INSERT' END;
    item_count := v_link_ins;  RETURN NEXT;
    item_section := 'LINK';    item_outcome := 'KEPT';           item_count := v_link_kept; RETURN NEXT;
    item_section := 'LINK';    item_outcome := 'SKIPPED_LIMIT';  item_count := v_link_lim;  RETURN NEXT;
    item_section := 'CONTACT'; item_outcome := CASE WHEN p_apply THEN 'INSERTED' ELSE 'WOULD_INSERT' END;
    item_count := v_cont_ins;  RETURN NEXT;
    item_section := 'CONTACT'; item_outcome := 'KEPT';           item_count := v_cont_kept; RETURN NEXT;
END;
$fn$;

-- 5) Inventory capture. p_target 'SHARED' = one row per project with shared (original) content, workspaceId NULL;
--    'WORKSPACE' = one row per (project, workspace of its agency) for every project that has shared content or content in
--    that workspace. Counts + hashes only (every contact and link is hashed; no bodies). Returns the rows written.
CREATE OR REPLACE FUNCTION project_content_capture_inventory(p_run_key text, p_phase text, p_target text,
                                                             p_workspace_id text, p_client_id integer)
    RETURNS integer
    LANGUAGE plpgsql
AS
$fn$
DECLARE
    v_rows integer;
BEGIN
    IF p_target = 'SHARED' THEN
        INSERT INTO "ProjectContentInventory" (id, "runKey", phase, "profileId", "clientId", "workspaceId",
                                               "briefPresent", "briefHash", links, "linksHash", contacts,
                                               "contactsArchived", "contactsOptedOut", "contactsHash")
        SELECT gen_random_uuid()::text, p_run_key, p_phase, c."profileId", c.id, NULL,
               c.brief IS NOT NULL, CASE WHEN c.brief IS NULL THEN NULL ELSE md5(c.brief) END,
               (SELECT count(*) FROM "ClientLink" l WHERE l."clientId" = c.id),
               (SELECT md5(COALESCE(string_agg(h, ',' ORDER BY h), ''))
                  FROM (SELECT md5(concat_ws('|', l.url, l.label, l.access)) AS h
                          FROM "ClientLink" l WHERE l."clientId" = c.id) lh),
               (SELECT count(*) FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" IS NULL),
               (SELECT count(*) FROM "ClientContact" k
                 WHERE k."clientId" = c.id AND k."workspaceId" IS NULL AND k."archivedAt" IS NOT NULL),
               (SELECT count(*) FROM "ClientContact" k
                 WHERE k."clientId" = c.id AND k."workspaceId" IS NULL AND (k."emailUnsubscribedAt" IS NOT NULL OR EXISTS (SELECT 1 FROM "ClientEmailOptOut" o WHERE o."profileId" = k."profileId" AND o.email = k.email))),
               (SELECT md5(COALESCE(string_agg(h, ',' ORDER BY h), ''))
                  FROM (SELECT md5(concat_ws('|', k.name, COALESCE(k.email, ''), COALESCE(k."phoneE164", ''),
                                             COALESCE(k."projectId"::text, ''),
                                             COALESCE(k.note, ''), (k."archivedAt" IS NOT NULL)::text,
                                             ((k."emailUnsubscribedAt" IS NOT NULL OR EXISTS (SELECT 1 FROM "ClientEmailOptOut" o WHERE o."profileId" = k."profileId" AND o.email = k.email)))::text)) AS h
                          FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" IS NULL) kh)
          FROM "Client" c
         WHERE (p_client_id IS NULL OR c.id = p_client_id)
           AND (c.brief IS NOT NULL
                OR EXISTS (SELECT 1 FROM "ClientLink" l WHERE l."clientId" = c.id)
                OR EXISTS (SELECT 1 FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" IS NULL))
        ON CONFLICT DO NOTHING;
    ELSIF p_target = 'WORKSPACE' THEN
        INSERT INTO "ProjectContentInventory" (id, "runKey", phase, "profileId", "clientId", "workspaceId",
                                               "briefPresent", "briefHash", links, "linksHash", contacts,
                                               "contactsArchived", "contactsOptedOut", "contactsHash")
        SELECT gen_random_uuid()::text, p_run_key, p_phase, c."profileId", c.id, w.id,
               b.content IS NOT NULL, CASE WHEN b.content IS NULL THEN NULL ELSE md5(b.content) END,
               (SELECT count(*) FROM "ProjectWorkspaceLink" l WHERE l."clientId" = c.id AND l."workspaceId" = w.id),
               (SELECT md5(COALESCE(string_agg(h, ',' ORDER BY h), ''))
                  FROM (SELECT md5(concat_ws('|', l.url, l.label, l.access)) AS h
                          FROM "ProjectWorkspaceLink" l WHERE l."clientId" = c.id AND l."workspaceId" = w.id) lh),
               (SELECT count(*) FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" = w.id),
               (SELECT count(*) FROM "ClientContact" k
                 WHERE k."clientId" = c.id AND k."workspaceId" = w.id AND k."archivedAt" IS NOT NULL),
               (SELECT count(*) FROM "ClientContact" k
                 WHERE k."clientId" = c.id AND k."workspaceId" = w.id AND (k."emailUnsubscribedAt" IS NOT NULL OR EXISTS (SELECT 1 FROM "ClientEmailOptOut" o WHERE o."profileId" = k."profileId" AND o.email = k.email))),
               (SELECT md5(COALESCE(string_agg(h, ',' ORDER BY h), ''))
                  FROM (SELECT md5(concat_ws('|', k.name, COALESCE(k.email, ''), COALESCE(k."phoneE164", ''),
                                             COALESCE(k."projectId"::text, ''),
                                             COALESCE(k.note, ''), (k."archivedAt" IS NOT NULL)::text,
                                             ((k."emailUnsubscribedAt" IS NOT NULL OR EXISTS (SELECT 1 FROM "ClientEmailOptOut" o WHERE o."profileId" = k."profileId" AND o.email = k.email)))::text)) AS h
                          FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" = w.id) kh)
          FROM "Client" c
          JOIN "Workspace" w ON w."profileId" = c."profileId"
          LEFT JOIN "ProjectWorkspaceBrief" b ON b."clientId" = c.id AND b."workspaceId" = w.id
         WHERE (p_client_id IS NULL OR c.id = p_client_id)
           AND (p_workspace_id IS NULL OR w.id = p_workspace_id)
           AND (c.brief IS NOT NULL
                OR EXISTS (SELECT 1 FROM "ClientLink" l WHERE l."clientId" = c.id)
                OR EXISTS (SELECT 1 FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" IS NULL)
                OR b."clientId" IS NOT NULL
                OR EXISTS (SELECT 1 FROM "ProjectWorkspaceLink" l WHERE l."clientId" = c.id AND l."workspaceId" = w.id)
                OR EXISTS (SELECT 1 FROM "ClientContact" k WHERE k."clientId" = c.id AND k."workspaceId" = w.id))
        ON CONFLICT DO NOTHING;
    ELSE
        RAISE EXCEPTION 'project_content_capture_inventory: p_target must be SHARED or WORKSPACE, got %', p_target;
    END IF;
    GET DIAGNOSTICS v_rows = ROW_COUNT;
    RETURN v_rows;
END;
$fn$;

-- 6) Restore. "Restore" means: for the chosen scope (one workspace and/or one project, or everything), re-create from the
--    kept shared originals every converted item that is MISSING from the workspace copy — a link deleted after the
--    conversion, a copy a failed or partial conversion never made, or a workspace that has none. It never deletes or
--    overwrites anything the workspace holds now: links and contacts added after the conversion stay, edited copies stay
--    as edited, archived contacts stay archived, a brief written after the conversion is kept and only reported
--    (KEPT_DIFFERENT). Mode MISSING_OR_EMPTY also refills a workspace brief that is empty now (including an intentionally cleared brief). Use MISSING_ONLY by default; choose the other mode only deliberately.
--    p_apply = false is a dry run that only reports. An applied run records BEFORE_RESTORE / AFTER_RESTORE inventory rows
--    for the scope under a fresh run key, returned as the first row (item_section 'RUN').
CREATE OR REPLACE FUNCTION project_content_restore(p_workspace_id text, p_client_id integer, p_brief_mode text,
                                                   p_apply boolean)
    RETURNS TABLE (item_section text, item_outcome text, item_count bigint)
    LANGUAGE plpgsql
AS
$fn$
DECLARE
    v_run text := 'RESTORE-' || to_char(clock_timestamp(), 'YYYYMMDD-HH24MISS-MS') || '-'
                  || substr(gen_random_uuid()::text, 1, 8);
BEGIN
    item_section := 'RUN';
    item_outcome := CASE WHEN p_apply THEN v_run ELSE 'DRY_RUN' END;
    item_count := 0;
    RETURN NEXT;
    IF p_apply THEN
        PERFORM project_content_capture_inventory(v_run, 'BEFORE_RESTORE', 'WORKSPACE', p_workspace_id, p_client_id);
    END IF;
    RETURN QUERY SELECT * FROM project_content_copy(p_workspace_id, p_client_id, p_brief_mode, p_apply);
    IF p_apply THEN
        PERFORM project_content_capture_inventory(v_run, 'AFTER_RESTORE', 'WORKSPACE', p_workspace_id, p_client_id);
        INSERT INTO "ProjectContentConversionRun" (key) VALUES (v_run) ON CONFLICT DO NOTHING;
    END IF;
END;
$fn$;

-- 7) The one-time conversion (skipped once the 'V91' marker exists).
DO
$conv$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM "ProjectContentConversionRun" WHERE key = 'V91') THEN
        PERFORM project_content_capture_inventory('V91', 'BEFORE', 'SHARED', NULL, NULL);
        PERFORM 1 FROM project_content_copy(NULL, NULL, 'MISSING_ONLY', true);
        PERFORM project_content_capture_inventory('V91', 'AFTER', 'WORKSPACE', NULL, NULL);
        PERFORM project_content_capture_inventory('V91', 'SOURCE_AFTER', 'SHARED', NULL, NULL);
        INSERT INTO "ProjectContentConversionRun" (key) VALUES ('V91');
    END IF;
END
$conv$;
