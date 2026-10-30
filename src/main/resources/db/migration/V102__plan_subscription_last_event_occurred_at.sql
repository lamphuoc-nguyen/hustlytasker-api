-- E2E_BILLING_FIX_CHECKLIST B3 (OPEN_ITEMS N72, 2026-10-28) — thứ tự sự kiện subscription.* của Paddle.
--
-- Paddle không bảo đảm webhook tới đúng thứ tự xảy ra. Đo bằng test (BillingLifecycleIntegrationTest
-- anOlderSubscriptionEventArrivingLateDoesNotOverwriteANewerOne): một `subscription.updated` (status active) xảy ra TRƯỚC
-- lượt huỷ nhưng tới SAU đã kéo thuê bao CANCELED về ACTIVE. Cột này giữ `occurred_at` của sự kiện `subscription.*` mới nhất
-- đã áp; sự kiện `subscription.*` cũ hơn được ack mà không áp. `transaction.*` KHÔNG đi qua cột này: sổ tiền phải đủ, và đã
-- chống trùng theo `providerTransactionId`.
--
-- NULL = chưa áp sự kiện subscription.* nào (thuê bao cũ trước migration, thử, code) ⇒ sự kiện đầu tiên luôn được áp.
-- Additive, nullable, không default ⇒ chỉ đổi metadata.
--
-- Rollback (tay): ALTER TABLE "PlanSubscription" DROP COLUMN IF EXISTS "lastEventOccurredAt";
--                 DELETE FROM flyway_schema_history WHERE version = '102';
-- kèm bản API trước migration này (entity của nó không map cột này).

SET LOCAL lock_timeout = '10s';

ALTER TABLE "PlanSubscription" ADD COLUMN IF NOT EXISTS "lastEventOccurredAt" timestamp(3);
