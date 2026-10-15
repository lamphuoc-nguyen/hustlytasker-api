-- R4 / D7 reconciliation: ids and hashes only, never contact details, tokens or credentials.
-- The same snapshot function is used for the one-time baseline and every runtime transition/copy.
CREATE OR REPLACE FUNCTION folder_transition_snapshot(folder_id text) RETURNS jsonb
LANGUAGE sql STABLE AS $snapshot$
WITH RECURSIVE f AS (
    SELECT pf.*, c."profileId" AS profile_id, coalesce(c."parentId",c.id) AS brand_id
    FROM "ProjectFolder" pf JOIN "Client" c ON c.id=pf."clientId" WHERE pf.id=folder_id
), bound_tree AS (
    SELECT r.id FROM "ReviewFolder" r, f WHERE r."workspaceId"=f."workspaceId" AND r."deletedAt" IS NULL AND r."projectFolderId" IS NOT NULL
    UNION
    SELECT r.id FROM "ReviewFolder" r JOIN bound_tree b ON b.id=r."parentId", f WHERE r."workspaceId"=f."workspaceId" AND r."deletedAt" IS NULL
), parent_tree AS (
    SELECT r.id FROM "ReviewFolder" r, f
    WHERE r."workspaceId"=f."workspaceId" AND r."clientId"=f."clientId"::text
      AND r."deletedAt" IS NULL AND NOT EXISTS (SELECT 1 FROM bound_tree b WHERE b.id=r.id)
    UNION
    SELECT r.id FROM "ReviewFolder" r JOIN parent_tree p ON p.id=r."parentId", f
    WHERE r."workspaceId"=f."workspaceId" AND r."deletedAt" IS NULL AND NOT EXISTS (SELECT 1 FROM bound_tree b WHERE b.id=r.id)
), own_tree AS (
    SELECT r.id FROM "ReviewFolder" r, f WHERE r."projectFolderId"=f.id AND r."deletedAt" IS NULL
    UNION
    SELECT r.id FROM "ReviewFolder" r JOIN own_tree p ON p.id=r."parentId", f
    WHERE r."workspaceId"=f."workspaceId" AND r."deletedAt" IS NULL AND r."projectFolderId" IS NULL
), rows(section,item_id,body) AS (
    SELECT 'tasks', q.* FROM (SELECT t.id, jsonb_strip_nulls(to_jsonb(t)) FROM "Task" t, f WHERE t."workspaceId"=f."workspaceId" AND t."projectFolderId"=f.id) q
    UNION ALL
    SELECT 'tasksWithLegacyResources', q.* FROM (SELECT t.id, jsonb_strip_nulls(to_jsonb(t)) FROM "Task" t, f WHERE t."workspaceId"=f."workspaceId" AND t."projectFolderId"=f.id AND (nullif(t.resources,'') IS NOT NULL OR nullif(t.references,'') IS NOT NULL OR nullif(t."collectFilesLink",'') IS NOT NULL OR nullif(t."submissionFolder",'') IS NOT NULL)) q
    UNION ALL
    SELECT 'parentBrief', q.* FROM (SELECT b."clientId"::text, to_jsonb(b) FROM "ProjectWorkspaceBrief" b, f WHERE b."workspaceId"=f."workspaceId" AND b."clientId"=f."clientId") q
    UNION ALL
    SELECT 'parentLinks', q.* FROM (SELECT l.id, to_jsonb(l) FROM "ProjectWorkspaceLink" l, f WHERE l."workspaceId"=f."workspaceId" AND l."clientId"=f."clientId") q
    UNION ALL
    SELECT 'parentContacts', q.* FROM (SELECT c.id, to_jsonb(c) FROM "ClientContact" c, f WHERE c."workspaceId"=f."workspaceId" AND c."clientId"=f.brand_id AND (c."projectId" IS NULL OR c."projectId"=f."clientId") AND c."projectFolderId" IS NULL) q
    UNION ALL
    SELECT 'parentPages', q.* FROM (SELECT p.id, to_jsonb(p) FROM "ClientPage" p, f WHERE p."profileId"=f.profile_id AND p."clientId"=f."clientId") q
    UNION ALL
    SELECT 'parentStorageAssets', q.* FROM (SELECT a.id, to_jsonb(a) FROM "ReviewAsset" a, f WHERE a."workspaceId"=f."workspaceId" AND a."folderId" IN (SELECT id FROM parent_tree) AND a."taskId" IS NULL AND a."deletedAt" IS NULL) q
    UNION ALL
    SELECT 'parentStorageVersions', q.* FROM (SELECT v.id, to_jsonb(v) FROM "ReviewVersion" v JOIN "ReviewAsset" a ON a.id=v."assetId", f WHERE a."workspaceId"=f."workspaceId" AND a."folderId" IN (SELECT id FROM parent_tree) AND a."taskId" IS NULL AND a."deletedAt" IS NULL AND v."deletedAt" IS NULL) q
    UNION ALL
    SELECT 'folderOwnLinks', q.* FROM (SELECT l.id, to_jsonb(l) FROM "ProjectFolderLink" l, f WHERE l."projectFolderId"=f.id AND l."deletedAt" IS NULL) q
    UNION ALL
    SELECT 'folderOwnContacts', q.* FROM (SELECT c.id, to_jsonb(c) FROM "ClientContact" c, f WHERE c."projectFolderId"=f.id AND c."archivedAt" IS NULL) q
    UNION ALL
    SELECT 'folderOwnPages', q.* FROM (SELECT p.id, to_jsonb(p) FROM "ProjectFolderPage" p, f WHERE p."projectFolderId"=f.id AND p."deletedAt" IS NULL) q
    UNION ALL
    SELECT 'folderStorageRootAssets', q.* FROM (SELECT a.id, to_jsonb(a) FROM "ReviewAsset" a, f WHERE a."workspaceId"=f."workspaceId" AND a."folderId" IN (SELECT id FROM own_tree) AND a."deletedAt" IS NULL) q
    UNION ALL
    SELECT 'activeShareLinks', q.* FROM (SELECT s.id, to_jsonb(s) FROM "ShareLink" s JOIN "Task" t ON t.id=s."taskId", f WHERE t."projectFolderId"=f.id AND s."workspaceId"=f."workspaceId" AND s."revokedAt" IS NULL) q
    UNION ALL
    SELECT 'activePortalLinks', q.* FROM (SELECT s.id, to_jsonb(s) FROM "ClientShareLink" s, f WHERE s."profileId"=f.profile_id AND s."clientId" IN (f.brand_id,f."clientId") AND s."revokedAt" IS NULL) q
    UNION ALL
    SELECT 'activeInvites', q.* FROM (SELECT i.id, to_jsonb(i) FROM "ClientInvite" i JOIN "Task" t ON t.id=i."taskId", f WHERE t."projectFolderId"=f.id AND i."workspaceId"=f."workspaceId" AND i."revokedAt" IS NULL) q
    UNION ALL
    SELECT 'taskDirectAssets', q.* FROM (SELECT a.id, to_jsonb(a) FROM "ReviewAsset" a JOIN "Task" t ON t.id=a."taskId", f WHERE t."projectFolderId"=f.id AND a."workspaceId"=f."workspaceId") q
    UNION ALL
    SELECT 'taskProjectFiles', q.* FROM (SELECT p.id, to_jsonb(p) FROM "TaskProjectFile" p JOIN "Task" t ON t.id=p."taskId", f WHERE t."projectFolderId"=f.id AND t."workspaceId"=f."workspaceId") q
    UNION ALL
    SELECT 'storageNameCandidates', q.* FROM (SELECT r.id, to_jsonb(r) FROM "ReviewFolder" r JOIN "ReviewFolder" p ON p.id=r."parentId", f WHERE p."clientId"=f."clientId"::text AND r."workspaceId"=f."workspaceId" AND lower(r.name)=lower(f.name) AND r."deletedAt" IS NULL AND r."projectFolderId" IS NULL) q
), grouped AS (
    SELECT section, count(*) AS amount,
        jsonb_agg(jsonb_build_object('id',item_id,'hash',md5(body::text)) ORDER BY item_id) AS hashes
    FROM rows GROUP BY section
)
SELECT jsonb_build_object(
    'counts', jsonb_build_object('tasks', 0, 'tasksWithLegacyResources', 0, 'parentBrief', 0, 'parentLinks', 0, 'parentContacts', 0, 'parentPages', 0, 'parentStorageAssets', 0, 'parentStorageVersions', 0, 'folderOwnLinks', 0, 'folderOwnContacts', 0, 'folderOwnPages', 0, 'folderStorageRootAssets', 0, 'activeShareLinks', 0, 'activePortalLinks', 0, 'activeInvites', 0, 'taskDirectAssets', 0, 'taskProjectFiles', 0, 'storageNameCandidates', 0)
        || coalesce((SELECT jsonb_object_agg(section,amount) FROM grouped),'{}'::jsonb)
        || jsonb_build_object(
            'parentBriefHash', (SELECT md5(coalesce(b.content,'')) FROM "ProjectWorkspaceBrief" b, f WHERE b."clientId"=f."clientId" AND b."workspaceId"=f."workspaceId"),
            'folderOwnBriefPresent', EXISTS (SELECT 1 FROM "ProjectFolderBrief" b, f WHERE b."projectFolderId"=f.id AND nullif(b.content,'') IS NOT NULL)),
    'manifest', coalesce((SELECT jsonb_object_agg(section,hashes) FROM grouped),'{}'::jsonb)
        || jsonb_build_object('folderOwnBrief', (SELECT jsonb_build_object('hash',md5(coalesce(b.content,'')),'revision',b.revision) FROM "ProjectFolderBrief" b, f WHERE b."projectFolderId"=f.id))
);
$snapshot$;

INSERT INTO "FolderTransitionInventory" (id,"runKey",phase,"projectFolderId","workspaceId","clientId",counts,manifest)
SELECT 'baseline-v94-'||f.id, 'V94', 'BASELINE', f.id, f."workspaceId", f."clientId", s.data->'counts', s.data->'manifest'
FROM "ProjectFolder" f CROSS JOIN LATERAL (SELECT folder_transition_snapshot(f.id) AS data) s
WHERE f."deletedAt" IS NULL
  AND NOT EXISTS (SELECT 1 FROM "FolderTransitionRun" WHERE key='V94')
ON CONFLICT ("runKey",phase,"projectFolderId") DO NOTHING;
INSERT INTO "FolderTransitionRun" (key) VALUES ('V94') ON CONFLICT DO NOTHING;
