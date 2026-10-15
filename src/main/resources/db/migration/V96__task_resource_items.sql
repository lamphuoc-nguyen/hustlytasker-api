CREATE TABLE IF NOT EXISTS "ResourceFile" (
  id text PRIMARY KEY, "profileId" text NOT NULL, "workspaceId" text NOT NULL,
  "r2Key" text NOT NULL UNIQUE, "stagingKey" text NOT NULL UNIQUE, "uploadId" text,
  "taskId" text, "fileName" text NOT NULL, "contentType" text NOT NULL, "sizeBytes" bigint NOT NULL,
  status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','READY','FAILED')),
  sha256 text, "uploadedById" text NOT NULL, "idempotencyKey" text NOT NULL,
  "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "readyAt" timestamp, "expiresAt" timestamp,
  UNIQUE ("uploadedById","idempotencyKey"), CHECK ("sizeBytes">0 AND "sizeBytes"<=2147483648)
);
CREATE TABLE IF NOT EXISTS "TaskResourceItem" (
  id text PRIMARY KEY, "taskId" text NOT NULL REFERENCES "Task"(id) ON DELETE CASCADE, "workspaceId" text NOT NULL,
  slot text NOT NULL CHECK (slot IN ('RAW_FOOTAGE','BROLLS','COLLECT_FILES','SUBMISSION_FOLDER','REFERENCES','SCRIPT')),
  kind text NOT NULL CHECK (kind IN ('URL','FILE','LIBRARY_ASSET','LIBRARY_FOLDER')),
  url text, "resourceFileId" text REFERENCES "ResourceFile"(id) ON DELETE RESTRICT,
  "libraryAssetId" text, "libraryFolderId" text, label text, "sortOrder" integer NOT NULL DEFAULT 0,
  "createdById" text, "createdAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP, "legacySourceKey" text UNIQUE,
  CONSTRAINT "TaskResourceItem_kind_payload" CHECK (
    (kind='URL' AND url IS NOT NULL AND "resourceFileId" IS NULL AND "libraryAssetId" IS NULL AND "libraryFolderId" IS NULL) OR
    (kind='FILE' AND url IS NULL AND "resourceFileId" IS NOT NULL AND "libraryAssetId" IS NULL AND "libraryFolderId" IS NULL) OR
    (kind='LIBRARY_ASSET' AND url IS NULL AND "resourceFileId" IS NULL AND "libraryAssetId" IS NOT NULL AND "libraryFolderId" IS NULL) OR
    (kind='LIBRARY_FOLDER' AND url IS NULL AND "resourceFileId" IS NULL AND "libraryAssetId" IS NULL AND "libraryFolderId" IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS "TaskResourceItem_task_idx" ON "TaskResourceItem" ("taskId",slot,"sortOrder");
CREATE INDEX IF NOT EXISTS "TaskResourceItem_file_idx" ON "TaskResourceItem" ("resourceFileId") WHERE "resourceFileId" IS NOT NULL;
CREATE INDEX IF NOT EXISTS "ResourceFile_workspace_idx" ON "ResourceFile" ("workspaceId",status);
