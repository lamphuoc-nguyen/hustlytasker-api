-- Task Pricing in the client's own currency. "jobPriceUSD" stays what every report, invoice and payroll figure reads —
-- the client price in US dollars — and these two keep what was actually quoted: the currency and the amount in it.
-- "exchangeRate" keeps its meaning (VND per US dollar), so profit = jobPriceUSD × exchangeRate − wage holds as before.
ALTER TABLE "Task"
    ADD COLUMN "clientCurrency" text NOT NULL DEFAULT 'USD'
        CONSTRAINT "Task_clientCurrency_check"
            CHECK ("clientCurrency" IN ('USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    ADD COLUMN "clientPrice" numeric(65, 30);

-- Every price so far was quoted in dollars. The touch trigger (V51) is held off: the backfill is not an edit of any task,
-- and letting it run would set every task's "updatedAt" to the migration's time (cutover rehearsal 1, R1-1; as V72, V80).
ALTER TABLE "Task" DISABLE TRIGGER "Task_touch_updated_at";
UPDATE "Task" SET "clientPrice" = "jobPriceUSD" WHERE "clientPrice" IS NULL;
ALTER TABLE "Task" ENABLE TRIGGER "Task_touch_updated_at";
