-- Bước 1: thêm cột, cho phép NULL trước
ALTER TABLE "User" ADD COLUMN "updatedAt" timestamp(3) without time zone;

-- Bước 2: backfill dữ liệu cũ, dùng tạm createdAt làm giá trị khởi điểm
UPDATE "User" SET "updatedAt" = "createdAt" WHERE "updatedAt" IS NULL;

-- Bước 3: khóa NOT NULL sau khi đã backfill xong
ALTER TABLE "User" ALTER COLUMN "updatedAt" SET NOT NULL;