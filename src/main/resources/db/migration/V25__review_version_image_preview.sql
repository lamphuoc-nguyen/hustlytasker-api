-- AF C2 (OPEN_ITEMS N45 (2), Q-AF-4 = (a) chốt 2026-09-13): link khách TẮT tải chỉ được nhận bản PREVIEW thu nhỏ của ảnh
-- (~1600px cạnh dài, webp), không bao giờ bản gốc.
--
-- "previewKey"      — key R2 của bản preview (reviews/{ws}/previews/{versionId}.webp). Bản copy RV H6 chép nguyên giá trị
--                     này từ head nguồn ⇒ purge đếm tham chiếu như "thumbnailKey" (không suy chủ sở hữu từ key).
-- "previewFailedAt" — mốc server kết luận VĨNH VIỄN không sinh được preview (nguồn quá trần byte/pixel, ImageMagick không
--                     đọc được). Khác "chưa có": khách nhận 1342 thay vì 1341, janitor không thử lại. Lỗi TẠM (R2 lỗi, hàng
--                     đợi đầy, thiếu ImageMagick) KHÔNG ghi cột nào — hàng ở lại làm ứng viên cho janitor.
-- Hai cột loại trừ nhau theo cấu tạo: cả hai CAS ghi chỉ chạy khi cả hai đang NULL.
ALTER TABLE "ReviewVersion"
    ADD COLUMN "previewKey"      text,
    ADD COLUMN "previewFailedAt" timestamp(3) without time zone;

-- Ứng viên của ReviewPreviewJanitor (sweep 10 phút). Vị ngữ chỉ gồm hằng IS NULL — enum đi vào query bằng THAM SỐ (xem
-- javadoc ReviewVersionRepository) nên không đặt so sánh enum vào vị ngữ partial index; "mediaKind"/"pipelineStatus" là cột
-- khoá. Mọi version sống chưa có preview đều nằm trong index (kể cả video) — kích thước cỡ số version sống, chấp nhận được.
CREATE INDEX "ReviewVersion_previewPending_idx" ON "ReviewVersion" USING btree ("mediaKind", "pipelineStatus", "readyAt")
    WHERE "previewKey" IS NULL AND "previewFailedAt" IS NULL AND "deletedAt" IS NULL;
