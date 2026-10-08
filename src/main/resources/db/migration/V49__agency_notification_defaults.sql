-- Velox agency settings, "Notification event matrix" (VX-E18): an agency's defaults for which work events notify by which
-- channel. Only switches OFF are interesting — no row means on (today's behaviour), so an agency that never opens the
-- matrix keeps every notification it has now. A person's own settings still win where they exist (turning their email
-- off stays off). Enforced only where a send exists (see AgencyNotificationEvent); Slack / WhatsApp aren't stored —
-- there's no channel to send through.
CREATE TABLE "AgencyNotificationDefault" (
    id            text PRIMARY KEY,
    "profileId"   text      NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    event         text      NOT NULL,
    channel       text      NOT NULL
        CONSTRAINT "AgencyNotificationDefault_channel_check" CHECK (channel IN ('EMAIL', 'IN_APP')),
    enabled       boolean   NOT NULL,
    "updatedById" text,
    "updatedAt"   timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "AgencyNotificationDefault_profile_event_channel_key" UNIQUE ("profileId", event, channel)
);
