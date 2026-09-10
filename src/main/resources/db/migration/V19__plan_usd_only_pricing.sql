-- F17 · Giai đoạn H — "toàn bộ bảng giá tính bằng USD" (chủ dự án chốt 2026-09-10).
--
-- Vì sao có migration này thay vì sửa thẳng V17: V17 đã chạy trên DB local/CI, sửa tại chỗ là đổi
-- checksum Flyway ⇒ mọi DB đã áp V17 sẽ fail lúc khởi động. Thêm cột là đường duy nhất không phá ai.
--
-- Ghế phụ trước đây CHỈ tồn tại bằng VND ("extraSeatVnd" 165k/139k/109k, số lấy từ legacy khi đóng BG10),
-- trong khi gói đã có sẵn cả "monthlyUsd" lẫn "annualMonthlyUsd". Q10 (2026-09-10) chốt giá ghế đi THEO GÓI
-- ⇒ cần một cột USD tương ứng, nếu không 6 price ghế trong catalog Paddle không có nguồn số nào để đối chiếu.
--
-- Số USD: quy đổi theo đúng tỷ lệ ghế/gói của bảng VND rồi làm tròn — 165k÷990k × $35 = $5,83 ⇒ $6;
-- 139k÷3.290k × $119 = $5,03 ⇒ $5; 109k÷8.290k × $299 = $3,93 ⇒ $4. Giữ nguyên mô hình "gói càng to ghế càng rẻ".
--
-- Ba cột VND ("monthlyVnd", "annualMonthlyVnd", "extraSeatVnd") CỐ Ý GIỮ LẠI trong bảng: chúng đã bị gỡ khỏi
-- PlanResponse ở cùng lượt này nên không còn đường nào ra tới khách, và giữ cột là thứ lùi được — DROP COLUMN
-- thì không. Muốn dọn hẳn thì đó là một migration riêng, có chủ đích.

ALTER TABLE "Plan" ADD COLUMN "extraSeatUsd" numeric(12, 2);

UPDATE "Plan" SET "extraSeatUsd" = 6 WHERE code = 'STUDIO';
UPDATE "Plan" SET "extraSeatUsd" = 5 WHERE code = 'AGENCY';
UPDATE "Plan" SET "extraSeatUsd" = 4 WHERE code = 'SCALE';

-- Không đặt DEFAULT: một gói mới thêm sau này mà quên giá ghế phải ngã ở INSERT, không im lặng thành 0.
ALTER TABLE "Plan" ALTER COLUMN "extraSeatUsd" SET NOT NULL;
