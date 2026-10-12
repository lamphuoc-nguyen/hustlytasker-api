-- QA R3 money round (2026-10-09). Two independent, re-runnable parts; neither deletes or rewrites existing money.
--
-- 1. VQ-03 — one Record payment submission is ONE payment.
--    The client sends an operation key with each submission (HTTP header "Idempotency-Key"). The same key in the same workspace
--    names the same payment: a retry with the same payload returns it, another payload is refused (error 1600). The partial
--    UNIQUE index is the arbiter when two submissions with one key race: exactly one insert wins, the app answers every
--    other with the winner. Rows without a key (every row before this change, and old clients) are not constrained, so the
--    index builds on any existing data.
ALTER TABLE "Payment" ADD COLUMN IF NOT EXISTS "idempotencyKey" text;

CREATE UNIQUE INDEX IF NOT EXISTS "Payment_workspaceId_idempotencyKey_key"
    ON "Payment" USING btree ("workspaceId", "idempotencyKey")
    WHERE "idempotencyKey" IS NOT NULL;

-- 2. VQ-07 — an issued invoice prints the issuer it was issued under.
--    From this change on, createInvoiceRecord freezes the issuing agency's name in "billingSnapshot".issuerName next to the
--    bank fields, and both PDF routes print it from there instead of the live agency profile. Invoices issued before have no
--    issuerName in their snapshot: they are frozen here at the name their PDF printed until now — the agency of the
--    invoice's workspace (the same lookup the PDF used), else of the invoice's own profile. Only snapshots that are JSON
--    objects without an issuerName are touched, so a re-run never overwrites a frozen name; an invoice whose agency cannot
--    be found keeps its snapshot as is (its PDF falls back to the frozen beneficiary name).
UPDATE "Invoice" i
SET "billingSnapshot" = i."billingSnapshot" || jsonb_build_object('issuerName', p.name)
FROM "Profile" p
WHERE p.id = COALESCE((SELECT w."profileId" FROM "Workspace" w WHERE w.id = i."workspaceId"), i."profileId")
  AND jsonb_typeof(i."billingSnapshot") = 'object'
  AND i."billingSnapshot" -> 'issuerName' IS NULL
  AND p.name IS NOT NULL
  AND btrim(p.name) <> '';
