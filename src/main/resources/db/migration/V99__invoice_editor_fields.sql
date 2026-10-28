-- Invoice editor (2026-10-17): everything the admin can edit on the invoice "paper" is stored on the invoice itself, so the
-- PDF the client receives, the client portal and a re-download all print exactly what was issued.
--
-- Every statement is additive and re-runnable (IF NOT EXISTS / guarded constraints): it works on the production cutover chain
-- (V1 -> V99 in one go) and on an existing database already at V98. No existing row is rewritten: the new columns are NULL
-- (or 0) on invoices issued before, and every reader treats NULL exactly as it rendered them until now.
--
-- "Invoice":
--   title            the heading printed on the sheet ("INVOICE" when NULL);
--   dueDateLabel     the label next to the due date ("DUE DATE" when NULL);
--   poReference      the client's PO / reference line (none when NULL);
--   notes, terms     free text blocks under the totals (none when NULL);
--   paymentLink      an http(s) link printed with the payment information (none when NULL);
--   discountPercent  the invoice-level discount as entered when it was a percentage (NULL = entered as an amount, or none);
--   discountAmount   the invoice-level discount actually applied, in the invoice's currency (0 = none). The existing
--                    taxPercent/taxAmount columns (baseline, always 0 so far) carry the tax the editor applies;
--   idempotencyKey   the "Idempotency-Key" header of the create that issued it (NULL = none sent: every invoice before);
--   requestHash      SHA-256 of that create's body — a retry with the same key and the same body returns this invoice, the
--                    same key with another body is refused (1634). Partial UNIQUE index below = the arbiter of a race.
--   ("clientSnapshot", a baseline jsonb column this API never wrote, carries the BILL TO block frozen at issue on NEW
--   invoices. Rows issued by the legacy app may hold that app's presentation data there under other keys — left as is.)
-- "InvoiceItem":
--   sortOrder        the position of the line on the sheet (0-based; every existing line is 0 and keeps its id order);
--   discountPercent  a per-line discount (NULL = none); amount already carries the discounted line total;
--   groupLabel       the heading of the group the line is printed under (project / brand / free text; NULL = no group).
--
-- Lock footprint: metadata-only ADD COLUMN (constant defaults, no table rewrite on PostgreSQL >= 11), three CHECKs validated
-- on two small tables, and one partial unique index that is empty when built (no existing row has a key).

ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "title" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "dueDateLabel" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "poReference" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "notes" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "terms" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "paymentLink" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "discountPercent" numeric(65,30);
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "discountAmount" numeric(65,30) NOT NULL DEFAULT 0;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "idempotencyKey" text;
ALTER TABLE "Invoice" ADD COLUMN IF NOT EXISTS "requestHash" text;

ALTER TABLE "InvoiceItem" ADD COLUMN IF NOT EXISTS "sortOrder" integer NOT NULL DEFAULT 0;
ALTER TABLE "InvoiceItem" ADD COLUMN IF NOT EXISTS "discountPercent" numeric(65,30);
ALTER TABLE "InvoiceItem" ADD COLUMN IF NOT EXISTS "groupLabel" text;

CREATE UNIQUE INDEX IF NOT EXISTS "Invoice_workspaceId_idempotencyKey_key"
    ON "Invoice" USING btree ("workspaceId", "idempotencyKey")
    WHERE "idempotencyKey" IS NOT NULL;

-- ADD CONSTRAINT has no IF NOT EXISTS: guard each one by name so a re-run is a no-op.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'Invoice_discountAmount_check') THEN
        ALTER TABLE "Invoice" ADD CONSTRAINT "Invoice_discountAmount_check" CHECK ("discountAmount" >= 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'Invoice_discountPercent_check') THEN
        ALTER TABLE "Invoice" ADD CONSTRAINT "Invoice_discountPercent_check"
            CHECK ("discountPercent" IS NULL OR ("discountPercent" >= 0 AND "discountPercent" <= 100));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'InvoiceItem_discountPercent_check') THEN
        ALTER TABLE "InvoiceItem" ADD CONSTRAINT "InvoiceItem_discountPercent_check"
            CHECK ("discountPercent" IS NULL OR ("discountPercent" >= 0 AND "discountPercent" <= 100));
    END IF;
END $$;

-- Rollback (manual; loses only the editor fields, never money that was due — but an invoice issued with a discount or tax
-- then reads as if it had none, so roll back only before the editor was used):
-- DROP INDEX IF EXISTS "Invoice_workspaceId_idempotencyKey_key";
-- ALTER TABLE "InvoiceItem" DROP CONSTRAINT IF EXISTS "InvoiceItem_discountPercent_check",
--   DROP COLUMN "groupLabel", DROP COLUMN "discountPercent", DROP COLUMN "sortOrder";
-- ALTER TABLE "Invoice" DROP CONSTRAINT IF EXISTS "Invoice_discountPercent_check",
--   DROP CONSTRAINT IF EXISTS "Invoice_discountAmount_check", DROP COLUMN "requestHash", DROP COLUMN "idempotencyKey",
--   DROP COLUMN "discountAmount", DROP COLUMN "discountPercent", DROP COLUMN "paymentLink", DROP COLUMN "terms",
--   DROP COLUMN "notes", DROP COLUMN "poReference", DROP COLUMN "dueDateLabel", DROP COLUMN "title";
-- DELETE FROM flyway_schema_history WHERE version = '99';
