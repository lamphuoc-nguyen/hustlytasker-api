-- One-off, 31/10 (OPEN_ITEMS N111, N114). Delivered tasks with a live /r/ link but no Task."productLink" do nothing when a
-- client clicks them, and links on hustlytasker.xyz die with the old VPS. Two payroll periods carry the month of their lock.
-- Old values go to LegacyV86Archive first. The touch trigger is off for the update, so Task."updatedAt" stays as it was.
-- Run on the new VPS:
--   docker exec -i hustlytasker-local-db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < fix-delivery-links-and-period-names.sql
\set ON_ERROR_STOP on
\set base 'https://hustlytasker.com'
BEGIN;

CREATE TEMP TABLE delivery_fix ON COMMIT DROP AS
SELECT DISTINCT ON (t.id) t.id, t."productLink" AS old_link, :'base' || '/r/' || s.slug AS new_link
FROM "Task" t
JOIN "ReviewAsset" a ON a."taskId" = t.id AND a."deletedAt" IS NULL
JOIN "ShareLink" s ON s."taskId" = t.id AND s."revokedAt" IS NULL AND (s."expiresAt" IS NULL OR s."expiresAt" > now() AT TIME ZONE 'utc')
WHERE coalesce(t."productLink", '') = ''
  AND t.status IN ('Hoàn tất', 'Đã gửi video (khách)', 'Đã nhận feedback (khách)', 'Đã sửa feedback (khách)')
ORDER BY t.id, s."createdAt" DESC;

INSERT INTO delivery_fix
SELECT id, "productLink", replace("productLink", 'https://hustlytasker.xyz', :'base')
FROM "Task" WHERE "productLink" LIKE 'https://hustlytasker.xyz/%';

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'Task.productLink', id, jsonb_build_object('productLink', old_link, 'newLink', new_link) FROM delivery_fix;

ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";
UPDATE "Task" t SET "productLink" = f.new_link FROM delivery_fix f WHERE t.id = f.id;
ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";

INSERT INTO "LegacyV86Archive" ("sourceTable", "sourceId", "rowData")
SELECT 'PayrollPeriod.name', p.id, jsonb_build_object('name', p.name)
FROM "PayrollPeriod" p JOIN "Workspace" w ON w.id = p."workspaceId"
WHERE w.name IN ('August/2026', 'September/2026') AND p.name = 'October 2026';

UPDATE "PayrollPeriod" p SET name = CASE w.name WHEN 'August/2026' THEN 'August 2026' ELSE 'September 2026' END
FROM "Workspace" w WHERE w.id = p."workspaceId" AND w.name IN ('August/2026', 'September/2026') AND p.name = 'October 2026';

SELECT count(*) AS links_changed, count(*) FILTER (WHERE coalesce(old_link, '') = '') AS filled, count(*) FILTER (WHERE coalesce(old_link, '') <> '') AS moved_to_com FROM delivery_fix;
SELECT count(*) AS xyz_left FROM "Task" WHERE "productLink" LIKE '%hustlytasker.xyz%';
SELECT w.name AS folder, p.name AS period, p.status FROM "PayrollPeriod" p JOIN "Workspace" w ON w.id = p."workspaceId" WHERE w.name IN ('August/2026', 'September/2026');
COMMIT;
