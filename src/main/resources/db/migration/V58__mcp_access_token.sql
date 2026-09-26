-- BG7 B1 (OC F2, Q-OC-21 + Q-BG7-1, 2026-09-25) — token cá nhân cho máy chủ MCP.
--
-- Một token gắn MỘT (user, profile): AI dùng token hành động đúng bằng quyền của user đó trong profile đó.
-- Chỉ lưu SHA-256 hex của token (32 byte ngẫu nhiên, cùng khuôn Session.refreshTokenHash) — plaintext trả đúng
-- một lần lúc tạo. "sessionVersion" chụp User.sessionVersion lúc tạo: đổi/đặt lại mật khẩu, đăng xuất mọi thiết
-- bị, khoá user đều tăng số này ⇒ mọi token MCP chết theo, không cần event (D-BG7-5).
-- Q-BG7-1: phạm vi chọn lúc tạo (READ / READ_WRITE), hạn 30/90/365 ngày — không có token vĩnh viễn ⇒ NOT NULL.
-- Không có cron dọn: token hết hạn / thu hồi giữ lại làm vết audit (D-BG7-18).
CREATE TABLE "McpAccessToken" (
    id                text         PRIMARY KEY,
    "userId"          text         NOT NULL REFERENCES "User" (id) ON DELETE CASCADE,
    "profileId"       text         NOT NULL REFERENCES "Profile" (id) ON DELETE CASCADE,
    name              varchar(64)  NOT NULL,
    "tokenHash"       varchar(64)  NOT NULL,
    "displayHint"     varchar(24)  NOT NULL,
    scope             varchar(16)  NOT NULL,
    "sessionVersion"  integer      NOT NULL,
    "createdAt"       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "expiresAt"       timestamp    NOT NULL,
    "lastUsedAt"      timestamp,
    "revokedAt"       timestamp,
    "revokedByUserId" text         REFERENCES "User" (id) ON DELETE SET NULL,
    CONSTRAINT "McpAccessToken_tokenHash_key" UNIQUE ("tokenHash"),
    CONSTRAINT "McpAccessToken_scope_check" CHECK (scope IN ('READ', 'READ_WRITE')),
    CONSTRAINT "McpAccessToken_expiry_check" CHECK ("expiresAt" > "createdAt")
);

-- Đếm token còn hiệu lực của một (user, profile) cho trần 5 (D-BG7-9) + liệt kê "token của tôi".
CREATE INDEX "McpAccessToken_userId_profileId_active_idx" ON "McpAccessToken" ("userId", "profileId") WHERE "revokedAt" IS NULL;
-- Danh sách "tất cả token" của OWNER/ADMIN profile.
CREATE INDEX "McpAccessToken_profileId_idx" ON "McpAccessToken" ("profileId");
