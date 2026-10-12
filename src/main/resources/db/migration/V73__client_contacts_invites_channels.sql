-- Status automation v2, W5-C (owner decision 2026-10-04, "client notifications, Timeliner-style"): the agency keeps a
-- client CONTACT DIRECTORY per brand (and optionally per project), "Share -> Invite client" gives each chosen contact a
-- PERSONAL link (the client never types a name, email or PIN), and client messages go to each contact through the
-- channels the agency enabled for them (Email, WhatsApp, Slack). Four new tables, nothing existing is altered.

-- 1) ClientContact (module crm) — one person at a client. A brand is a root "Client"; a project is one of its
--    sub-clients (a campaign). "projectId" NULL = the contact hears about every task of the brand.
--    "profileId" is copied from the brand so the row sits on the profile tenant axis like "Client" and "ClientLink".
--    The Slack incoming-webhook URL is a secret: stored AES-GCM encrypted (TokenEncryptionService), with its last four
--    characters kept apart so lists can show "configured …abcd" without decrypting anything.
--    A channel toggle can be on only when its address exists — checked here as well as in the service.
--    "emailUnsubscribeToken": the token of the unsubscribe link every client email carries (per contact + channel —
--    only email has a link). Opting out stamps "emailUnsubscribedAt"; the agency's toggle is left alone, so the agency
--    cannot switch a person back on by editing the contact. A new email address clears the opt-out (a new address
--    has not opted out of anything).
CREATE TABLE "ClientContact" (
    id                      text PRIMARY KEY,
    "profileId"             text      NOT NULL,
    "clientId"              integer   NOT NULL REFERENCES "Client" (id) ON DELETE CASCADE,
    "projectId"             integer            REFERENCES "Client" (id) ON DELETE CASCADE,
    name                    text      NOT NULL,
    email                   text,
    "phoneE164"             text,
    "slackWebhookEncrypted" text,
    "slackWebhookLast4"     text,
    "emailEnabled"          boolean   NOT NULL DEFAULT false,
    "whatsappEnabled"       boolean   NOT NULL DEFAULT false,
    "slackEnabled"          boolean   NOT NULL DEFAULT false,
    note                    text,
    "emailUnsubscribeToken" text      NOT NULL,
    "emailUnsubscribedAt"   timestamp,
    "createdById"           text,
    "createdAt"             timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"             timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "archivedAt"            timestamp,
    CONSTRAINT "ClientContact_email_needs_address" CHECK (NOT "emailEnabled" OR email IS NOT NULL),
    CONSTRAINT "ClientContact_whatsapp_needs_address" CHECK (NOT "whatsappEnabled" OR "phoneE164" IS NOT NULL),
    CONSTRAINT "ClientContact_slack_needs_address" CHECK (NOT "slackEnabled" OR "slackWebhookEncrypted" IS NOT NULL),
    CONSTRAINT "ClientContact_project_not_brand" CHECK ("projectId" IS NULL OR "projectId" <> "clientId")
);

CREATE UNIQUE INDEX "ClientContact_emailUnsubscribeToken_key" ON "ClientContact" ("emailUnsubscribeToken");
CREATE INDEX "ClientContact_clientId_idx" ON "ClientContact" ("clientId");
CREATE INDEX "ClientContact_projectId_idx" ON "ClientContact" ("projectId") WHERE "projectId" IS NOT NULL;

-- 2) ClientInvite (module crm) — one contact invited to one task. The personal link's token is 256-bit random:
--    "tokenHash" (sha256) is the only lookup, and "tokenEncrypted" (AES-GCM) lets later messages rebuild the same link
--    without the token ever being stored in plain text. Inviting the same contact again reuses the live invite — the
--    partial unique index makes that hold under concurrent clicks (INSERT ... ON CONFLICT DO NOTHING, then re-read).
CREATE TABLE "ClientInvite" (
    id               text PRIMARY KEY,
    "workspaceId"    text      NOT NULL,
    "contactId"      text      NOT NULL REFERENCES "ClientContact" (id) ON DELETE CASCADE,
    "taskId"         text      NOT NULL REFERENCES "Task" (id) ON DELETE CASCADE,
    "tokenHash"      text      NOT NULL,
    "tokenEncrypted" text      NOT NULL,
    "createdById"    text,
    "createdAt"      timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "revokedAt"      timestamp,
    "revokedById"    text,
    "lastOpenedAt"   timestamp
);

CREATE UNIQUE INDEX "ClientInvite_tokenHash_key" ON "ClientInvite" ("tokenHash");
CREATE UNIQUE INDEX "ClientInvite_live_contact_task_key" ON "ClientInvite" ("contactId", "taskId") WHERE "revokedAt" IS NULL;
CREATE INDEX "ClientInvite_workspace_task_idx" ON "ClientInvite" ("workspaceId", "taskId");

-- 3) ClientInviteSession (module crm) — which guest session (review's "GuestSession") a personal link opened. The
--    session itself carries the contact's name + email like any guest's, so comments and decisions read the same; this
--    row is how a later message finds the CONTACT behind a session (its channels, its personal link), and how revoking
--    the invite or archiving the contact ends the sessions it opened.
CREATE TABLE "ClientInviteSession" (
    "guestSessionId" text      PRIMARY KEY REFERENCES "GuestSession" (id) ON DELETE CASCADE,
    "inviteId"       text      NOT NULL REFERENCES "ClientInvite" (id) ON DELETE CASCADE,
    "workspaceId"    text      NOT NULL,
    "createdAt"      timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX "ClientInviteSession_inviteId_idx" ON "ClientInviteSession" ("inviteId");

-- 4) ClientMessageDelivery (module clientchannel) — the delivery log of client messages, and their dedupe: AT MOST ONE
--    message per person per channel per event. The sender claims a row (status PENDING) with
--    INSERT ... ON CONFLICT DO NOTHING before it calls the channel; whoever inserts sends, everyone else does nothing.
--    The row then ends SENT, MOCKED (local/test, or WhatsApp before the owner provides keys), FAILED (logged, never
--    thrown to the caller — spec section 15) or SKIPPED (the channel cannot carry this message, e.g. no template).
--    A row left PENDING means the process died mid-send; it is not retried (at most once, never twice).
--    "recipientKey": normalised email / E.164 phone / contact id (Slack) — never a secret.
CREATE TABLE "ClientMessageDelivery" (
    id             text PRIMARY KEY,
    "workspaceId"  text      NOT NULL,
    "taskId"       text               REFERENCES "Task" (id) ON DELETE CASCADE,
    "contactId"    text,
    "recipientKey" text      NOT NULL,
    channel        text      NOT NULL
                             CONSTRAINT "ClientMessageDelivery_channel_check" CHECK (channel IN ('EMAIL', 'WHATSAPP', 'SLACK')),
    kind           text      NOT NULL,
    "eventKey"     text      NOT NULL,
    status         text      NOT NULL
                             CONSTRAINT "ClientMessageDelivery_status_check"
                                 CHECK (status IN ('PENDING', 'SENT', 'MOCKED', 'FAILED', 'SKIPPED')),
    error          text,
    "createdAt"    timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "ClientMessageDelivery_event_recipient_channel_key" UNIQUE ("eventKey", "recipientKey", channel)
);

CREATE INDEX "ClientMessageDelivery_workspace_task_idx" ON "ClientMessageDelivery" ("workspaceId", "taskId");
