-- NULL remains the legacy view. An explicit empty array is a different, valid selection.
ALTER TABLE "Task" ADD COLUMN IF NOT EXISTS "propertySet" text[];
ALTER TABLE "Task" ADD COLUMN IF NOT EXISTS "propertySetOrigin" text;

CREATE OR REPLACE FUNCTION task_property_catalog(profile_id text, client_id integer)
RETURNS text[] LANGUAGE sql STABLE AS $$
  SELECT ARRAY['MANAGER','ASSIGNEE','DEADLINE','TASK_TYPE','PRICING','PERIOD','TAGS',
    'RAW_FOOTAGE','BROLLS','COLLECT_FILES','SUBMISSION_FOLDER','REFERENCES']::text[] ||
    coalesce((SELECT array_agg('col:' || c.id ORDER BY c."sortOrder", c.id)
      FROM "TaskColumn" c WHERE c."profileId"=profile_id AND
      (c."clientId"=client_id OR c."clientId"=(SELECT "parentId" FROM "Client" WHERE id=client_id AND "profileId"=profile_id))), ARRAY[]::text[])
$$;

CREATE OR REPLACE FUNCTION task_property_add(current_keys text[], added text[])
RETURNS text[] LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE WHEN current_keys IS NULL THEN NULL ELSE
    ARRAY(SELECT DISTINCT k FROM unnest(current_keys || added) k ORDER BY k) END
$$;
