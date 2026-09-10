-- F17 · Subscription & payment — Giai đoạn B (2026-09-09). Bảy bảng MỚI của module `billing`; KHÔNG bảng nào
-- trong số này có trong V1__baseline.sql (đã grep: baseline chỉ có BillingProfile / GuestSubscription /
-- PushSubscription — ba khái niệm khác, F17 §⚠️). Đây là tiền NGƯỜI DÙNG trả cho TA; `Payment`/`Invoice`/
-- `BillingProfile` của `finance` là tiền khách của họ trả cho họ — hai dòng tiền, không dùng chung bảng.
--
-- Số hiệu: V14 (P7) · V15 (P4) · V16 (clientv2) đã dùng trong lúc F17 tạm dừng — checklist ghi V14 rồi V17;
-- kiểm `ls db/migration` là nguồn sự thật, không phải tài liệu.
--
-- ⚠️ TÊN BẢNG CỐ Ý KHÔNG VA với bản Next.js (nhánh claude/billing-2026-07 có model Subscription /
-- SubscriptionOrder / SubscriptionPayment / RedemptionCode / CodeRedemption; push lên Neon chưa xác nhận):
-- PlanSubscription, PlanRedemptionCode, PlanCodeRedemption. Lúc G2 (cutover Neon) phải kiểm các bảng legacy
-- đó có tồn tại không — nếu có, chúng là dữ liệu cần xét di trú, không phải bảng để F17 đè lên.
--
-- Enum-bằng-text + CHECK constraint, KHÔNG enum Postgres — bài học F15 B (NAMED_ENUM trên String làm đỏ 481
-- test lúc boot) và tiền lệ V7 (Task.status). Cột camelCase bọc nháy kép, đúng nếp toàn baseline.

-- ---------------------------------------------------------------------------------------------------
-- Plan — danh mục gói, đúng 3 hàng (D3.1). Seed ở cuối file từ agency_manager/src/lib/billing/plans.ts.
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "Plan"
(
    code                     text                                                     NOT NULL,
    label                    text                                                     NOT NULL,
    "monthlyVnd"             numeric(19, 2)                                           NOT NULL,
    "annualMonthlyVnd"       numeric(19, 2)                                           NOT NULL,
    "monthlyUsd"             numeric(19, 2)                                           NOT NULL,
    "annualMonthlyUsd"       numeric(19, 2)                                           NOT NULL,
    "seatsIncluded"          integer                                                  NOT NULL,
    "seatCap"                integer                                                  NOT NULL,
    "extraSeatVnd"           numeric(19, 2)                                           NOT NULL,
    -- byte THẬP PHÂN (GB = 10^9) vì R2 tính tiền theo GB thập phân; bigint vì 3 TB vượt int.
    "storageBytes"           bigint                                                   NOT NULL,
    -- D3.2: trần riêng khi TRIALING — hàng phòng thủ duy nhất của kỳ thử không thẻ.
    "trialStorageBytes"      bigint                                                   NOT NULL,
    "trialDays"              integer                                                  NOT NULL,
    "videoQuality"           text                                                     NOT NULL,
    -- NULL = không giới hạn (không dùng 0/-1 — legacy ghi mỗi cách đó từng bị đọc nhầm).
    "fairUseMinutesPerMonth" integer,
    "invoicesPerMonth"       integer,
    "portalClients"          integer,
    "profilesIncluded"       integer                                                  NOT NULL,
    "retentionDays"          integer                                                  NOT NULL,
    features                 jsonb                                                    NOT NULL,
    "sortOrder"              integer                                                  NOT NULL,
    "createdAt"              timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt"              timestamp(3) without time zone                           NOT NULL,
    CONSTRAINT "Plan_pkey" PRIMARY KEY (code),
    CONSTRAINT plan_code_known_value CHECK (code IN ('STUDIO', 'AGENCY', 'SCALE')),
    CONSTRAINT plan_video_quality_known_value CHECK ("videoQuality" IN ('BASIC', 'HD_1080P', 'UHD_4K')),
    CONSTRAINT plan_seat_cap_gte_included CHECK ("seatCap" >= "seatsIncluded")
);

-- ---------------------------------------------------------------------------------------------------
-- PlanSubscription — một gói gắn vào MỘT profile sở hữu, phủ tối đa profilesIncluded profile qua pool.
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "PlanSubscription"
(
    id                     text                                                     NOT NULL,
    "ownerProfileId"       text                                                     NOT NULL,
    "planCode"             text                                                     NOT NULL,
    status                 text                           DEFAULT 'PENDING'         NOT NULL,
    -- §2.4-A.3: phải có NGAY từ migration đầu — thêm sau là ALTER lên bảng đang giữ tiền thật.
    "billingInterval"      text                           DEFAULT 'MONTH'           NOT NULL,
    -- BG10 (đóng 2026-09-09): ghế mua thêm; trần hiệu lực = min(seatCap, seatsIncluded + purchasedSeats).
    "purchasedSeats"       integer                        DEFAULT 0                 NOT NULL,
    "trialEndsAt"          timestamp(3) without time zone,
    "currentPeriodStart"   timestamp(3) without time zone,
    "currentPeriodEnd"     timestamp(3) without time zone,
    "graceEndsAt"          timestamp(3) without time zone,
    "canceledAt"           timestamp(3) without time zone,
    -- D11: chỉ id do cổng trả về, KHÔNG BAO GIỜ dữ liệu thẻ.
    "paddleCustomerId"     text,
    "paddleSubscriptionId" text,
    -- Q-A2-4 (legacy D4): override là trần THAY THẾ; overrideUntil NULL = vĩnh viễn; overrideNote bắt buộc
    -- khi cấp (CHECK bên dưới: có bất kỳ override nào thì phải có note).
    "overrideSeats"        integer,
    "overrideStorageBytes" bigint,
    "overrideUntil"        timestamp(3) without time zone,
    "overrideNote"         text,
    version                bigint                         DEFAULT 0                 NOT NULL,
    "createdAt"            timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "updatedAt"            timestamp(3) without time zone                           NOT NULL,
    CONSTRAINT "PlanSubscription_pkey" PRIMARY KEY (id),
    -- ON DELETE RESTRICT có chủ ý: không có đường xoá cứng Profile nào (P6 Q-P6-1 = (a), F17 D2 mục 3 cấm
    -- thêm), và nếu ai đó thêm sau này thì một thuê bao đang có tiền phải CHẶN nó, không âm thầm biến mất.
    CONSTRAINT "PlanSubscription_ownerProfileId_fkey" FOREIGN KEY ("ownerProfileId")
        REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT "PlanSubscription_planCode_fkey" FOREIGN KEY ("planCode")
        REFERENCES "Plan" (code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT plan_subscription_status_known_value CHECK (status IN
        ('PENDING', 'TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
    CONSTRAINT plan_subscription_interval_known_value CHECK ("billingInterval" IN ('MONTH', 'YEAR')),
    CONSTRAINT plan_subscription_purchased_seats_nonneg CHECK ("purchasedSeats" >= 0),
    CONSTRAINT plan_subscription_override_needs_note CHECK (
        ("overrideSeats" IS NULL AND "overrideStorageBytes" IS NULL AND "overrideUntil" IS NULL)
        OR "overrideNote" IS NOT NULL)
);

CREATE UNIQUE INDEX "PlanSubscription_ownerProfileId_key" ON "PlanSubscription" USING btree ("ownerProfileId");
CREATE UNIQUE INDEX "PlanSubscription_paddleSubscriptionId_key" ON "PlanSubscription" USING btree ("paddleSubscriptionId");
-- Sweep D8 / cron hết hạn quét theo cặp này (khuôn legacy @@index([status, currentPeriodEnd])).
CREATE INDEX "PlanSubscription_status_currentPeriodEnd_idx" ON "PlanSubscription" USING btree (status, "currentPeriodEnd");
CREATE INDEX "PlanSubscription_status_trialEndsAt_idx" ON "PlanSubscription" USING btree (status, "trialEndsAt");

-- ---------------------------------------------------------------------------------------------------
-- PlanSubscriptionMember — pool profile (Q-A2-3). profileId UNIQUE: một profile ở đúng một pool.
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "PlanSubscriptionMember"
(
    id               text                                                     NOT NULL,
    "subscriptionId" text                                                     NOT NULL,
    "profileId"      text                                                     NOT NULL,
    "addedAt"        timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "PlanSubscriptionMember_pkey" PRIMARY KEY (id),
    CONSTRAINT "PlanSubscriptionMember_subscriptionId_fkey" FOREIGN KEY ("subscriptionId")
        REFERENCES "PlanSubscription" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT "PlanSubscriptionMember_profileId_fkey" FOREIGN KEY ("profileId")
        REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE CASCADE
);

CREATE UNIQUE INDEX "PlanSubscriptionMember_profileId_key" ON "PlanSubscriptionMember" USING btree ("profileId");
CREATE INDEX "PlanSubscriptionMember_subscriptionId_idx" ON "PlanSubscriptionMember" USING btree ("subscriptionId");

-- ---------------------------------------------------------------------------------------------------
-- SubscriptionEvent — nhật ký chuyển trạng thái, append-only (D8 đọc để đối soát).
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "SubscriptionEvent"
(
    id               text                                                     NOT NULL,
    "subscriptionId" text                                                     NOT NULL,
    "profileId"      text                                                     NOT NULL,
    type             text                                                     NOT NULL,
    "fromStatus"     text,
    "toStatus"       text,
    source           text                                                     NOT NULL,
    "webhookEventId" text,
    note             text,
    "occurredAt"     timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "SubscriptionEvent_pkey" PRIMARY KEY (id),
    CONSTRAINT "SubscriptionEvent_subscriptionId_fkey" FOREIGN KEY ("subscriptionId")
        REFERENCES "PlanSubscription" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT subscription_event_source_known_value CHECK (source IN
        ('WEBHOOK', 'CODE', 'OVERRIDE', 'SYSTEM', 'USER')),
    CONSTRAINT subscription_event_from_known_value CHECK ("fromStatus" IS NULL OR "fromStatus" IN
        ('PENDING', 'TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
    CONSTRAINT subscription_event_to_known_value CHECK ("toStatus" IS NULL OR "toStatus" IN
        ('PENDING', 'TRIALING', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED'))
);

CREATE INDEX "SubscriptionEvent_subscriptionId_occurredAt_idx" ON "SubscriptionEvent" USING btree ("subscriptionId", "occurredAt");
CREATE INDEX "SubscriptionEvent_profileId_idx" ON "SubscriptionEvent" USING btree ("profileId");

-- ---------------------------------------------------------------------------------------------------
-- GatewayTransaction — sổ tiền, ghi TRƯỚC khi khớp; SET NULL cả hai FK để sổ sống sót chủ của nó.
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "GatewayTransaction"
(
    id                      text                                                     NOT NULL,
    provider                text                                                     NOT NULL,
    "providerTransactionId" text                                                     NOT NULL,
    "subscriptionId"        text,
    "profileId"             text,
    amount                  numeric(19, 2)                                           NOT NULL,
    currency                text                                                     NOT NULL,
    status                  text                                                     NOT NULL,
    "occurredAt"            timestamp(3) without time zone                           NOT NULL,
    "matchedAt"             timestamp(3) without time zone,
    "rawPayload"            jsonb                                                    NOT NULL,
    "createdAt"             timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "GatewayTransaction_pkey" PRIMARY KEY (id),
    CONSTRAINT "GatewayTransaction_subscriptionId_fkey" FOREIGN KEY ("subscriptionId")
        REFERENCES "PlanSubscription" (id) ON UPDATE CASCADE ON DELETE SET NULL,
    CONSTRAINT "GatewayTransaction_profileId_fkey" FOREIGN KEY ("profileId")
        REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE SET NULL,
    CONSTRAINT gateway_transaction_status_known_value CHECK (status IN
        ('PENDING', 'COMPLETED', 'FAILED', 'REFUNDED'))
);

-- Lớp chống ghi trùng: cổng retry webhook là chuyện chắc chắn.
CREATE UNIQUE INDEX "GatewayTransaction_provider_providerTransactionId_key"
    ON "GatewayTransaction" USING btree (provider, "providerTransactionId");
CREATE INDEX "GatewayTransaction_subscriptionId_idx" ON "GatewayTransaction" USING btree ("subscriptionId");
CREATE INDEX "GatewayTransaction_profileId_idx" ON "GatewayTransaction" USING btree ("profileId");
CREATE INDEX "GatewayTransaction_createdAt_idx" ON "GatewayTransaction" USING btree ("createdAt");

-- ---------------------------------------------------------------------------------------------------
-- PlanRedemptionCode / PlanCodeRedemption — gift/trial code (Q-A2-2, khuôn legacy D2 2026-08-03).
-- ---------------------------------------------------------------------------------------------------
CREATE TABLE "PlanRedemptionCode"
(
    id                text                                                     NOT NULL,
    code              text                                                     NOT NULL,
    "planCode"        text                                                     NOT NULL,
    "durationDays"    integer                                                  NOT NULL,
    "maxUses"         integer                        DEFAULT 1                 NOT NULL,
    "usedCount"       integer                        DEFAULT 0                 NOT NULL,
    "redeemExpiresAt" timestamp(3) without time zone,
    note              text                                                     NOT NULL,
    "revokedAt"       timestamp(3) without time zone,
    "createdById"     text                                                     NOT NULL,
    "createdAt"       timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "PlanRedemptionCode_pkey" PRIMARY KEY (id),
    CONSTRAINT "PlanRedemptionCode_planCode_fkey" FOREIGN KEY ("planCode")
        REFERENCES "Plan" (code) ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT plan_redemption_code_duration_positive CHECK ("durationDays" > 0),
    CONSTRAINT plan_redemption_code_uses_sane CHECK ("maxUses" > 0 AND "usedCount" >= 0 AND "usedCount" <= "maxUses")
);

CREATE UNIQUE INDEX "PlanRedemptionCode_code_key" ON "PlanRedemptionCode" USING btree (code);

CREATE TABLE "PlanCodeRedemption"
(
    id               text                                                     NOT NULL,
    "codeId"         text                                                     NOT NULL,
    "profileId"      text                                                     NOT NULL,
    "subscriptionId" text                                                     NOT NULL,
    "redeemedAt"     timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "PlanCodeRedemption_pkey" PRIMARY KEY (id),
    CONSTRAINT "PlanCodeRedemption_codeId_fkey" FOREIGN KEY ("codeId")
        REFERENCES "PlanRedemptionCode" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT "PlanCodeRedemption_profileId_fkey" FOREIGN KEY ("profileId")
        REFERENCES "Profile" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT "PlanCodeRedemption_subscriptionId_fkey" FOREIGN KEY ("subscriptionId")
        REFERENCES "PlanSubscription" (id) ON UPDATE CASCADE ON DELETE CASCADE
);

-- Một profile không nhập lại cùng một code (chặn cộng dồn maxUses của code chiến dịch).
CREATE UNIQUE INDEX "PlanCodeRedemption_codeId_profileId_key" ON "PlanCodeRedemption" USING btree ("codeId", "profileId");
CREATE INDEX "PlanCodeRedemption_profileId_idx" ON "PlanCodeRedemption" USING btree ("profileId");

-- ---------------------------------------------------------------------------------------------------
-- Seed Plan — chép NGUYÊN số từ plans.ts (chủ sản phẩm duyệt 2026-08-03; đối chiếu F17 §2.5 2026-09-09).
-- Dung lượng: 250 GB / 1 TB / 3 TB thập phân. Trial: 14 ngày, trần 100 GB khi TRIALING (legacy TRIAL.storageBytes).
-- Studio: hoá đơn 5/tháng, khách portal 10; Agency/Scale: NULL = không giới hạn.
-- ---------------------------------------------------------------------------------------------------
INSERT INTO "Plan" (code, label, "monthlyVnd", "annualMonthlyVnd", "monthlyUsd", "annualMonthlyUsd",
                    "seatsIncluded", "seatCap", "extraSeatVnd", "storageBytes", "trialStorageBytes", "trialDays",
                    "videoQuality", "fairUseMinutesPerMonth", "invoicesPerMonth", "portalClients",
                    "profilesIncluded", "retentionDays", features, "sortOrder", "createdAt", "updatedAt")
VALUES ('STUDIO', 'Studio', 990000, 790000, 35, 29,
        5, 10, 165000, 250000000000, 100000000000, 14,
        'HD_1080P', 400, 5, 10,
        1, 30,
        '["VELOX","MARKETPLACE_PUBLISH","SHARE_LINK_PROTECTION","PAYROLL_FULL","INVOICING","CLIENT_PORTAL","WHITE_LABEL"]'::jsonb,
        1, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('AGENCY', 'Agency', 3290000, 2690000, 119, 99,
        15, 25, 139000, 1000000000000, 100000000000, 14,
        'HD_1080P', 1500, NULL, NULL,
        3, 90,
        '["VELOX","MARKETPLACE_PUBLISH","SHARE_LINK_PROTECTION","PAYROLL_FULL","INVOICING","CLIENT_PORTAL","WHITE_LABEL","PAYROLL_EXPORT","FINANCE_SUITE","CLIENT_INTAKE","MCP","VERSION_COMPARE","ANALYTICS"]'::jsonb,
        2, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
       ('SCALE', 'Scale', 8290000, 6690000, 299, 249,
        30, 60, 109000, 3000000000000, 100000000000, 14,
        'UHD_4K', 4000, NULL, NULL,
        5, 365,
        '["VELOX","MARKETPLACE_PUBLISH","SHARE_LINK_PROTECTION","PAYROLL_FULL","INVOICING","CLIENT_PORTAL","WHITE_LABEL","PAYROLL_EXPORT","FINANCE_SUITE","CLIENT_INTAKE","MCP","VERSION_COMPARE","ANALYTICS"]'::jsonb,
        3, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP);
