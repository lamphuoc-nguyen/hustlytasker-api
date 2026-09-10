-- F17 · H24 — chủ dự án chốt 2026-09-10: "GIỮ QUYỀN TỚI CUỐI KỲ" (hybrid).
--
-- Bối cảnh đã ĐO, không phải phỏng đoán: Paddle KHÔNG hoãn được việc đổi gói. `PATCH /subscriptions` đổi
-- `items` NGAY (quan sát trên sandbox 2026-09-10: items chuyển từ giá AGENCY sang giá STUDIO tức thì), và
-- tài liệu Paddle định nghĩa `scheduled_change` chỉ sinh ra từ pause/cancel/resume — không có plan change.
-- `proration_billing_mode` chỉ quyết định TIỀN đi lúc nào, không quyết định items đổi lúc nào.
--
-- D9 hứa với khách "xuống gói áp cuối kỳ". Hai cột này giữ lời hứa đó mà KHÔNG nói dối về phía cổng:
--   * `planCode` vẫn là **gói bên Paddle** (nhờ webhook đọc theo id giá, xem SubscriptionLifecycleServiceImpl)
--     ⇒ đối soát (c) hằng đêm vẫn khớp, không WARN giả.
--   * `retainedPlanCode` là **gói dùng để tính quyền** cho tới `effectivePlanFrom` = hết kỳ đã trả tiền;
--     từ mốc đó quyền chuyển sang chính `planCode`. Đọc thành một câu: *"gói cũ áp tới ngày X, sau đó
--     entitlement chuyển sang gói mới"*.
-- Tức đây là quyền CỘNG THÊM có hạn, không phải một nguồn sự thật thứ hai về gói.
--
-- Tới mốc đó, **cron tự cắt** (BillingJanitor sweep (b)) đưa hai cột về NULL — KHÔNG chờ webhook Paddle,
-- vì phía Paddle đã xong phần billing từ lúc khách bấm; việc còn lại thuần tuý là của mình.

ALTER TABLE "PlanSubscription"
    ADD COLUMN "retainedPlanCode" text,
    ADD COLUMN "effectivePlanFrom" timestamp(3);

-- Cùng khuôn FK với planCode: giữ tên gói hợp lệ, và không cho xoá Plan còn được ai đó giữ quyền.
ALTER TABLE "PlanSubscription"
    ADD CONSTRAINT "PlanSubscription_retainedPlanCode_fkey"
    FOREIGN KEY ("retainedPlanCode") REFERENCES "Plan"(code) ON UPDATE CASCADE ON DELETE RESTRICT;

-- Sweep (b) quét theo mốc hết hạn.
CREATE INDEX "PlanSubscription_effectivePlanFrom_idx"
    ON "PlanSubscription" ("effectivePlanFrom") WHERE "effectivePlanFrom" IS NOT NULL;
