-- Velox "Create a new Brand" (VX-E01): a brand's image, and whether it is a client's or the agency's own.
--   CLIENT   — the client reviews and approves work shared with them (portal links, client conversation).
--   INTERNAL — for the team only: no portal link can be issued and there is no client conversation.
-- Read on the ROOT client (the brand); a campaign under a brand follows it. Every existing client is a CLIENT brand.
ALTER TABLE "Client"
    ADD COLUMN "brandKind" text NOT NULL DEFAULT 'CLIENT'
        CONSTRAINT "Client_brandKind_check" CHECK ("brandKind" IN ('CLIENT', 'INTERNAL')),
    -- A public URL from the image pipeline (512×512 WebP, like the agency logo); null = initials.
    ADD COLUMN "logoUrl" text;
