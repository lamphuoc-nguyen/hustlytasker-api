-- Task Pricing, both sides in any billing currency. The client may be billed in dong too, and the editor may be paid
-- in any of the currencies a client can be billed in. Payroll still counts VND — "value"/"wageVND" stay the editor's pay
-- in dong (converted when paid in another currency) — and these two keep the pay as agreed.
ALTER TABLE "Task" DROP CONSTRAINT "Task_clientCurrency_check";
ALTER TABLE "Task"
    ADD CONSTRAINT "Task_clientCurrency_check"
        CHECK ("clientCurrency" IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    ADD COLUMN "editorCurrency" text NOT NULL DEFAULT 'VND'
        CONSTRAINT "Task_editorCurrency_check"
            CHECK ("editorCurrency" IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    ADD COLUMN "editorAmount" numeric(65, 30);

-- Every editor so far was paid in dong.
-- A backfill, not an edit: the V51 touch trigger is held off so no task's "updatedAt" moves (round E Q4, as V72/V80).
ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";

UPDATE "Task" SET "editorAmount" = COALESCE("wageVND", "value") WHERE "editorAmount" IS NULL;

ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";
