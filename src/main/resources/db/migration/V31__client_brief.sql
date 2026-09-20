-- Velox project page, "Project brief": the shared requirements for a project (campaign, style, common
-- outputs) written once. Tasks inherit it as context but keep their own Instructions (notesVi/notesEn).
-- Rich-text HTML from the same editor as task notes; like task notes it is stored as sent and sanitized
-- by the frontend (DOMPurify) both before saving and on every render. NULL = no brief yet.
ALTER TABLE "Client"
    ADD COLUMN "brief"          text,
    ADD COLUMN "briefUpdatedAt" timestamp,
    ADD COLUMN "briefUpdatedById" text;
