-- E2E_BILLING_FIX_CHECKLIST C2 (OPEN_ITEMS N71, Q-E2E-1 = (a), 2026-10-28) — lịch sử id thuê bao Paddle đã gỡ khỏi bản ghi.
--
-- Một tổ chức vẫn MỘT dòng "PlanSubscription". Khách huỷ hẳn (CANCELED/EXPIRED) rồi mua lại thì Paddle tạo thuê bao `sub_`
-- MỚI mang custom_data.subscriptionId của dòng cũ; trước bảng này dòng cũ còn giữ `sub_` cũ nên luật N47-2 (id Paddle đã gắn
-- thắng custom_data) từ chối sự kiện của `sub_` mới ⇒ tiền vào sổ "chưa khớp", tổ chức vẫn khoá. Nay checkout lại trên dòng
-- CANCELED/EXPIRED chuyển `sub_` cũ vào đây rồi xoá khỏi dòng; sự kiện mang một id đã nằm trong bảng này (sự kiện trễ của
-- thuê bao cũ) không bao giờ được gắn lại.
--
--   "paddleSubscriptionId"  khoá chính ⇒ một id Paddle chỉ được gỡ một lần, và tra "id này đã bị gỡ chưa" là một lần dò PK.
--   "subscriptionId"        dòng PlanSubscription từng giữ id đó. FK CASCADE: dòng gốc mất thì không còn gì để sự kiện trễ
--                           khớp vào (custom_data trỏ tới một id không tồn tại), nên lịch sử của nó cũng không cần giữ.
--   "reason"                vì sao gỡ — hiện chỉ 'resubscribe' (checkout lại sau khi huỷ hẳn); CHECK liệt kê đủ giá trị.
--
-- Rollback (tay): DROP TABLE IF EXISTS "PlanSubscriptionGatewayHistory"; DELETE FROM flyway_schema_history WHERE version = '103';
-- kèm bản API trước migration này. Lưu ý: id Paddle đã gỡ chỉ còn trong bảng này + SubscriptionEvent "gateway_detached".

SET LOCAL lock_timeout = '10s';

CREATE TABLE IF NOT EXISTS "PlanSubscriptionGatewayHistory" (
    "paddleSubscriptionId" text                           NOT NULL,
    "subscriptionId"       text                           NOT NULL,
    "detachedAt"           timestamp(3) without time zone NOT NULL,
    reason                 text                           NOT NULL,
    CONSTRAINT "PlanSubscriptionGatewayHistory_pkey" PRIMARY KEY ("paddleSubscriptionId"),
    CONSTRAINT "PlanSubscriptionGatewayHistory_subscriptionId_fkey" FOREIGN KEY ("subscriptionId")
        REFERENCES "PlanSubscription" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT "PlanSubscriptionGatewayHistory_reason_check" CHECK (reason IN ('resubscribe'))
);

CREATE INDEX IF NOT EXISTS "PlanSubscriptionGatewayHistory_subscriptionId_idx"
    ON "PlanSubscriptionGatewayHistory" ("subscriptionId");
