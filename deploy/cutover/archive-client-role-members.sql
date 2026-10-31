-- One-off, 31/10: legacy WorkspaceMember rows with role CLIENT crash the WorkspaceRole enum, so Global View and the members and
-- task lists of the two affected workspaces answer 500. The eight users are LOCKED, with no tasks and no other membership.
-- Keeps each row in LegacyV86Archive, then deletes it. To restore, insert back from "rowData".
-- Run on the new VPS:
--   docker exec -i hustlytasker-local-db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < archive-client-role-members.sql
\set ON_ERROR_STOP on
BEGIN;

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'WorkspaceMember', id, to_jsonb(m) FROM "WorkspaceMember" m WHERE role = 'CLIENT';

DELETE FROM "WorkspaceMember" WHERE role = 'CLIENT';

DO $$
DECLARE
    archived bigint := (SELECT count(*) FROM "LegacyV86Archive" WHERE "sourceTable" = 'WorkspaceMember');
    left_over bigint := (SELECT count(*) FROM "WorkspaceMember" WHERE role NOT IN ('OWNER', 'ADMIN', 'MEMBER'));
BEGIN
    IF archived <> 8 OR left_over <> 0 THEN
        RAISE EXCEPTION 'archived=% left_over=%', archived, left_over;
    END IF;
END $$;

SELECT role, count(*) FROM "WorkspaceMember" GROUP BY 1 ORDER BY 2 DESC;
COMMIT;
