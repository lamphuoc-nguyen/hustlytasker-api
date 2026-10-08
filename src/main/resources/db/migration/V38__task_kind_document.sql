-- Velox "New task" type picker (VX-D26): what a task delivers, chosen when it's created.
--   MEDIA    — video, image or audio: uploaded, versioned and reviewed (every task before this migration).
--   DOCUMENT — script, brief or other text written in the app's own editor; no file to download.
--   PARENT   — one main deliverable whose outputs (variants/formats) each keep their own version history.
ALTER TABLE "Task"
    ADD COLUMN kind                  text    NOT NULL DEFAULT 'MEDIA'
        CONSTRAINT "Task_kind_check" CHECK (kind IN ('MEDIA', 'DOCUMENT', 'PARENT')),
    -- A DOCUMENT task's text. Autosaved with its own compare-and-set counter, NOT the task's `version`: typing must
    -- not invalidate every open copy of the task (status, assignee...), and a status change must not refuse a save.
    ADD COLUMN document              text,
    ADD COLUMN "documentVersion"     integer NOT NULL DEFAULT 0,
    ADD COLUMN "documentUpdatedAt"   timestamp,
    ADD COLUMN "documentUpdatedById" text;
