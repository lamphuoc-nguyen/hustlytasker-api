-- One-off, cutover night only, while R2 is blocked: neon-sync.sh points old images at R2, where they cannot be read, so this
-- points them back at Vercel Blob. When R2 is back, copy any image missing from hustly-public/legacy-blob/, then run the
-- same five updates with the two prefixes swapped.
-- Run on the new VPS after neon-sync.sh:
--   docker exec -i hustlytasker-local-db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < restore-blob-image-links.sql
\set ON_ERROR_STOP on
\set r2 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/'
\set blob 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/'
BEGIN;

UPDATE "User" SET "avatarUrl" = replace("avatarUrl", :'r2', :'blob') WHERE "avatarUrl" LIKE :'r2' || '%';
UPDATE "User" SET "paymentQrUrl" = replace("paymentQrUrl", :'r2', :'blob') WHERE "paymentQrUrl" LIKE :'r2' || '%';
UPDATE "Profile" SET "logoUrl" = replace("logoUrl", :'r2', :'blob') WHERE "logoUrl" LIKE :'r2' || '%';
UPDATE "Profile" SET "bannerUrl" = replace("bannerUrl", :'r2', :'blob') WHERE "bannerUrl" LIKE :'r2' || '%';
UPDATE "Notification" SET "avatarUrl" = replace("avatarUrl", :'r2', :'blob') WHERE "avatarUrl" LIKE :'r2' || '%';

SELECT (SELECT count(*) FROM "User" WHERE "avatarUrl" LIKE '%r2.dev/legacy-blob/%' OR "paymentQrUrl" LIKE '%r2.dev/legacy-blob/%')
     + (SELECT count(*) FROM "Profile" WHERE "logoUrl" LIKE '%r2.dev/legacy-blob/%' OR "bannerUrl" LIKE '%r2.dev/legacy-blob/%')
     + (SELECT count(*) FROM "Notification" WHERE "avatarUrl" LIKE '%r2.dev/legacy-blob/%') AS r2_links_left;
SELECT (SELECT count(*) FROM "User" WHERE "avatarUrl" LIKE '%blob.vercel-storage.com%') AS avatars,
       (SELECT count(*) FROM "User" WHERE "paymentQrUrl" LIKE '%blob.vercel-storage.com%') AS payment_qrs,
       (SELECT count(*) FROM "Profile" WHERE "logoUrl" LIKE '%blob.vercel-storage.com%' OR "bannerUrl" LIKE '%blob.vercel-storage.com%') AS profiles,
       (SELECT count(*) FROM "Notification" WHERE "avatarUrl" LIKE '%blob.vercel-storage.com%') AS notifications;
COMMIT;
