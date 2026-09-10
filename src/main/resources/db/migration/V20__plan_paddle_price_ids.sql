-- F17 · "pricing không hardcode, lưu trong DB, admin đổi được" (chủ dự án chốt 2026-09-10) — và chốt kèm
-- một ràng buộc quan trọng hơn: **admin KHÔNG tự gõ số tiền**. Admin chỉ trỏ gói sang một price id của
-- Paddle; số tiền thì hệ thống ĐỌC VỀ từ Paddle (lúc lưu price id, và sau đó qua webhook price.updated).
--
-- Vì sao ràng buộc đó đúng: tiền thực sự trừ khách nằm trong catalog Paddle, không nằm ở bảng này. Cho admin
-- gõ tay số tiền là dựng sẵn hai nguồn sự thật rồi hy vọng chúng khớp — đúng lớp lỗi mà BillingJanitor (c)
-- phải đi đối soát hằng đêm để phát hiện. Đọc về từ Paddle thì chỉ còn MỘT nguồn, và bảng này là bản sao.
--
-- 12 khoá PADDLE_PRICE_* trong env bị BỎ cùng lượt này: id giá là dữ liệu vận hành (đổi được lúc chạy),
-- không phải cấu hình môi trường (phải deploy mới đổi được). Còn lại trong env chỉ là credential.

ALTER TABLE "Plan"
    ADD COLUMN "paddlePriceIdMonth"     text,
    ADD COLUMN "paddlePriceIdYear"      text,
    ADD COLUMN "paddleSeatPriceIdMonth" text,
    ADD COLUMN "paddleSeatPriceIdYear"  text,
    -- NULL = chưa bao giờ đồng bộ với Paddle ⇒ số tiền trong bảng này mới chỉ là seed, chưa phải giá thật.
    ADD COLUMN "priceSyncedAt"          timestamp;

-- Một price id chỉ được thuộc về đúng một gói: trỏ hai gói vào cùng một dòng giá là bán hai thứ khác nhau
-- với cùng số tiền và không đối soát được. Partial index để nhiều gói cùng bỏ trống vẫn hợp lệ.
CREATE UNIQUE INDEX "Plan_paddlePriceIdMonth_key"
    ON "Plan" ("paddlePriceIdMonth") WHERE "paddlePriceIdMonth" IS NOT NULL;
CREATE UNIQUE INDEX "Plan_paddlePriceIdYear_key"
    ON "Plan" ("paddlePriceIdYear") WHERE "paddlePriceIdYear" IS NOT NULL;
CREATE UNIQUE INDEX "Plan_paddleSeatPriceIdMonth_key"
    ON "Plan" ("paddleSeatPriceIdMonth") WHERE "paddleSeatPriceIdMonth" IS NOT NULL;
CREATE UNIQUE INDEX "Plan_paddleSeatPriceIdYear_key"
    ON "Plan" ("paddleSeatPriceIdYear") WHERE "paddleSeatPriceIdYear" IS NOT NULL;
