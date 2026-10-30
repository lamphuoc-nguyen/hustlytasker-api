-- SQL_AUDIT_FIX_CHECKLIST D4 (OPEN_ITEMS N80, Q-SQL-1 = (a), 2026-10-29) — thứ tự sự kiện transaction.* của Paddle.
--
-- transaction.completed / transaction.payment_failed đổi trạng thái thuê bao mà không so thứ tự: một payment_failed của lần
-- thử trước tới SAU lần trả thành công kéo thuê bao đã trả tiền về PAST_DUE (kèm thư "thu tiền thất bại"), và một
-- payment_failed cũ hơn lượt huỷ kéo CANCELED sang PAST_DUE. Cột này giữ `occurred_at` của sự kiện transaction.* mới nhất đã
-- ĐỔI trạng thái; transaction.* chỉ đổi trạng thái khi xảy ra SAU cả cột này lẫn "lastEventOccurredAt" (V102, subscription.*).
-- Tách cột riêng thay vì gộp vào "lastEventOccurredAt": completed và subscription.updated của cùng một lần gia hạn cách nhau
-- vài ms — dùng chung một mốc thì subscription.updated tới sau mà sớm hơn chút sẽ bị bỏ cả gói (kỳ, items, plan — N26).
-- Ghi sổ tiền ("GatewayTransaction") không phụ thuộc cột này.
--
-- NULL = chưa áp sự kiện transaction.* nào sau migration ⇒ sự kiện đầu tiên chỉ còn so với "lastEventOccurredAt".
-- Additive, nullable, không default ⇒ chỉ đổi metadata.
--
-- Rollback (tay): ALTER TABLE "PlanSubscription" DROP COLUMN IF EXISTS "lastPaymentEventOccurredAt";
--                 DELETE FROM flyway_schema_history WHERE version = '105';
-- kèm bản API trước migration này (entity của nó không map cột này).

SET LOCAL lock_timeout = '10s';

ALTER TABLE "PlanSubscription" ADD COLUMN IF NOT EXISTS "lastPaymentEventOccurredAt" timestamp(3);
