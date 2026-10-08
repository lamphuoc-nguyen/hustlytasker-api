-- Velox project discussion (VX-D29): an @mention in a project's discussion. DDL-only, its own migration — Postgres
-- won't use a value added by ALTER TYPE ... ADD VALUE in the same transaction (the V5/V18/V37 pattern).
ALTER TYPE public."NotificationType" ADD VALUE 'DISCUSSION_MENTION';
