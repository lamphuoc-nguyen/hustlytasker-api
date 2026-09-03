-- H7 (F09-19) / BG1 — vá "link duyệt có mật khẩu": ClientShareLink.passphraseHash đã tồn tại từ
-- V1__baseline.sql nhưng KHÔNG service nào đọc nó, nên một link có đặt mật khẩu hoạt động y hệt link
-- không đặt. Bảng này là phần trạng thái còn thiếu: bằng chứng rằng một trình duyệt ĐÃ mở khoá.
--
-- Cùng hình dạng với "ShareLinkUnlock" của F08 (V8__guest_share_extensions.sql) một cách CÓ CHỦ Ý —
-- OPEN_ITEMS H7 ghi rõ "mô hình theo cụm /unlock sẵn có của F08, đừng phát minh cơ chế song song".
--
-- ⚠️ HAI BẢNG RIÊNG, KHÔNG GỘP. "ShareLinkUnlock" FK sang "ShareLink" (F08, /r/{slug}); bảng này FK
-- sang "ClientShareLink" (F09, /share/{token}). package-info của cả `review` lẫn `portal` đều ghi
-- "hai không gian token tách biệt, không được lẫn" — dùng chung một bảng unlock sẽ làm đúng điều đó
-- trở nên khả thi qua cửa sau, vì tokenHash là UNIQUE TOÀN CỤC trong mỗi bảng.
CREATE TABLE "ClientShareLinkUnlock"
(
    id                   text                                                     NOT NULL,
    "clientShareLinkId"  text                                                     NOT NULL,
    "tokenHash"          text                                                     NOT NULL,
    "expiresAt"          timestamp(3) without time zone                           NOT NULL,
    "createdAt"          timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "ClientShareLinkUnlock_pkey" PRIMARY KEY (id),
    -- ON DELETE CASCADE: thu hồi bằng cách xoá link thì mọi bằng chứng mở khoá của nó chết theo. Thu
    -- hồi bằng revokedAt (đường thường dùng, msg#41) không đụng bảng này — không cần, vì gate kiểm
    -- revokedAt TRƯỚC khi kiểm passphrase.
    CONSTRAINT "ClientShareLinkUnlock_clientShareLinkId_fkey" FOREIGN KEY ("clientShareLinkId")
        REFERENCES "ClientShareLink" (id) ON UPDATE CASCADE ON DELETE CASCADE
);

CREATE UNIQUE INDEX "ClientShareLinkUnlock_tokenHash_key" ON "ClientShareLinkUnlock" USING btree ("tokenHash");
CREATE INDEX "ClientShareLinkUnlock_clientShareLinkId_idx" ON "ClientShareLinkUnlock" USING btree ("clientShareLinkId");
-- Janitor quét theo cột này, đúng khuôn "ShareLinkUnlock_expiresAt_idx" — và ở đây janitor TỒN TẠI
-- ngay từ đầu (PortalShareJanitor), không phải một lời hứa để lại cho người sau như V8 đã làm.
CREATE INDEX "ClientShareLinkUnlock_expiresAt_idx" ON "ClientShareLinkUnlock" USING btree ("expiresAt");
