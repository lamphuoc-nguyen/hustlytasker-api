-- Each member is paid in a currency of their own choosing, per workspace (a payroll period). No row = dong, as
-- everyone was paid before. Payroll keeps counting dong internally (Task.value, Payroll.baseSalary/bonus/totalAmount);
-- the payout columns record what was actually paid, in which currency, and the VND rate of that currency at the time.
CREATE TABLE "PayoutCurrency" (
    id            text                           NOT NULL PRIMARY KEY,
    "workspaceId" text                           NOT NULL
        REFERENCES "Workspace" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    "userId"      text                           NOT NULL
        REFERENCES "User" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    currency      text                           NOT NULL
        CONSTRAINT "PayoutCurrency_currency_check"
            CHECK (currency IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    "createdAt"   timestamp(3) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt"   timestamp(3) without time zone,
    CONSTRAINT "PayoutCurrency_workspaceId_userId_key" UNIQUE ("workspaceId", "userId")
);

ALTER TABLE "Payroll"
    ADD COLUMN "payoutCurrency" text NOT NULL DEFAULT 'VND'
        CONSTRAINT "Payroll_payoutCurrency_check"
            CHECK ("payoutCurrency" IN ('VND', 'USD', 'AUD', 'CAD', 'SGD', 'HKD', 'NZD', 'EUR', 'GBP', 'CNY')),
    ADD COLUMN "payoutAmount" numeric(65, 30),
    ADD COLUMN "payoutRate" numeric(65, 30);

-- Every payment so far was made in dong.
UPDATE "Payroll" SET "payoutAmount" = "totalAmount", "payoutRate" = 1 WHERE "payoutAmount" IS NULL;
