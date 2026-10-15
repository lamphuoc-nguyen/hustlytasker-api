CREATE OR REPLACE FUNCTION task_resource_trim(value text)
RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT btrim(value,(SELECT string_agg(chr(n),'') FROM generate_series(1,32) n))
$$;

-- Exact legacy parser: packed segments are trimmed, the last occurrence wins; unprefixed strings are retained.
CREATE OR REPLACE FUNCTION task_resource_legacy_values(resources text, refs text, collect text, submission text)
RETURNS TABLE(slot text, value text) LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE raw text := ''; broll text := ''; sub text := ''; ref text := ''; script text := ''; segment text;
BEGIN
  IF resources IS NOT NULL THEN
    IF left(resources,4) <> 'RAW:' THEN raw := resources;
    ELSE
      FOREACH segment IN ARRAY string_to_array(resources,'|') LOOP
        segment := task_resource_trim(segment);
        IF left(segment,4)='RAW:' THEN raw:=task_resource_trim(substr(segment,5));
        ELSIF left(segment,6)='BROLL:' THEN broll:=task_resource_trim(substr(segment,7));
        ELSIF left(segment,11)='SUBMISSION:' THEN sub:=task_resource_trim(substr(segment,12)); END IF;
      END LOOP;
    END IF;
  END IF;
  IF refs IS NOT NULL THEN
    IF left(refs,4)<>'REF:' THEN ref:=refs;
    ELSE
      FOREACH segment IN ARRAY string_to_array(refs,'|') LOOP
        segment:=task_resource_trim(segment);
        IF left(segment,4)='REF:' THEN ref:=task_resource_trim(substr(segment,5));
        ELSIF left(segment,7)='SCRIPT:' THEN script:=task_resource_trim(substr(segment,8)); END IF;
      END LOOP;
    END IF;
  END IF;
  RETURN QUERY SELECT v.s,v.v FROM (VALUES ('RAW_FOOTAGE',raw),('BROLLS',broll),('SUBMISSION_FOLDER',sub),
    ('REFERENCES',ref),('SCRIPT',script),('COLLECT_FILES',collect),('SUBMISSION_FOLDER',submission)) v(s,v)
    WHERE v.v IS NOT NULL AND task_resource_trim(v.v)<>'';
END $$;

CREATE TABLE IF NOT EXISTS "TaskResourceImport" (
  "taskId" text PRIMARY KEY, "sourceHash" text NOT NULL, "importedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
-- Keep all original Task columns. The marker also prevents reruns resurrecting a resource removed after import.
WITH source AS (
  SELECT t.id task_id,t."workspaceId" ws,r.slot,r.value,
    t.id || ':' || r.slot || ':' || md5(r.value) source_key,
    CASE WHEN r.value ~ '^(https?://(localhost(:[0-9]+)?|127\.0\.0\.1(:[0-9]+)?|hustlytasker\.xyz))?/dashboard/files\?'
      THEN substring(r.value from '[?&]asset=([^&#]+)') END asset_id,
    CASE WHEN r.value ~ '^(https?://(localhost(:[0-9]+)?|127\.0\.0\.1(:[0-9]+)?|hustlytasker\.xyz))?/dashboard/files\?'
      THEN substring(r.value from '[?&]folder=([^&#]+)') END folder_id
  FROM "Task" t CROSS JOIN LATERAL task_resource_legacy_values(t.resources,t."references",t."collectFilesLink",t."submissionFolder") r
  WHERE t."workspaceId" IS NOT NULL AND NOT EXISTS (SELECT 1 FROM "TaskResourceImport" i WHERE i."taskId"=t.id)
), resolved AS (
  SELECT DISTINCT ON (s.source_key) s.*,
    CASE WHEN a.id IS NOT NULL THEN 'LIBRARY_ASSET' WHEN s.asset_id IS NULL AND f.id IS NOT NULL THEN 'LIBRARY_FOLDER' ELSE 'URL' END kind
  FROM source s LEFT JOIN "ReviewAsset" a ON a.id=s.asset_id AND a."workspaceId"=s.ws
    LEFT JOIN "ReviewFolder" f ON f.id=s.folder_id AND f."workspaceId"=s.ws
  ORDER BY s.source_key
)
INSERT INTO "TaskResourceItem" (id,"taskId","workspaceId",slot,kind,url,"libraryAssetId","libraryFolderId","sortOrder","legacySourceKey")
SELECT 'legacy-resource-' || md5(source_key),task_id,ws,slot,kind,
  CASE WHEN kind='URL' THEN value END,
  CASE WHEN kind='LIBRARY_ASSET' THEN asset_id END,CASE WHEN kind='LIBRARY_FOLDER' THEN folder_id END,
  (row_number() OVER (PARTITION BY task_id,slot ORDER BY source_key)-1)::integer,source_key
FROM resolved ON CONFLICT DO NOTHING;

INSERT INTO "TaskResourceImport" ("taskId","sourceHash")
SELECT id,md5(jsonb_build_array(resources,"references","collectFilesLink","submissionFolder")::text)
FROM "Task" WHERE "workspaceId" IS NOT NULL ON CONFLICT DO NOTHING;
