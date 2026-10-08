-- Velox agency settings, "Media & workflow" (VX-E06): three review automations. All off by default — a workspace keeps
-- today's hand-driven review until an admin turns one on.
--   advanceParentOnOutputsApproved — a parent deliverable goes to the client by itself once the team has approved every
--                                    one of its outputs; the outputs' decisions are then cleared for the client round.
--   reopenAfterClientFeedback      — a client who comments on a cut (without pressing "request changes") reopens the
--                                    task for changes 30 minutes after their last comment, so related notes land as one.
--   autoSubmitRevisedVersions      — a revised cut uploaded after changes were requested goes back for review by itself
--                                    once it has finished processing (what "Confirm fix done" does by hand).
ALTER TABLE "WorkspaceSettings"
    ADD COLUMN "advanceParentOnOutputsApproved" boolean NOT NULL DEFAULT false,
    ADD COLUMN "reopenAfterClientFeedback"      boolean NOT NULL DEFAULT false,
    ADD COLUMN "autoSubmitRevisedVersions"      boolean NOT NULL DEFAULT false;
