-- Project Level View: where a project stands, set by the team — In Progress, In Revisions, Client Approval, Done,
-- or Archived. NULL = not set by hand; the board then reads it from the project's tasks.
ALTER TABLE "Client"
    ADD COLUMN "projectStage" text
        CONSTRAINT "Client_projectStage_check"
            CHECK ("projectStage" IN ('IN_PROGRESS', 'IN_REVISIONS', 'CLIENT_APPROVAL', 'DONE', 'ARCHIVED'));
