-- Velox sidebar: root clients sit under a group heading ("Retainer clients", "One-off projects").
-- NULL = no group, the client shows at the tree's top level (e.g. the agency's own internal client).
-- text + CHECK rather than a native enum: adding a group later is one constraint swap, not ALTER TYPE.
-- Only root clients carry a group; sub-clients show under their parent (enforced in ClientService).
ALTER TABLE "Client"
    ADD COLUMN "clientGroup" text
        CONSTRAINT "Client_clientGroup_check" CHECK ("clientGroup" IN ('RETAINER', 'ONE_OFF'));
