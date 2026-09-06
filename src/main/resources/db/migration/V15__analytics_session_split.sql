-- P4 Giai đoạn G · `Q-P4-2` = (a) — TÁCH bảng: phiên PHÂN TÍCH ra khỏi phiên ĐĂNG NHẬP.
--
-- ĐÂY LÀ MIGRATION ĐẦU TIÊN CỦA CẢ P4. Giai đoạn A→F đóng với 0 migration (8 bảng của P4 đều đã có
-- DDL từ `V1__baseline.sql`); bảng dưới đây là bảng DUY NHẤT P4 tạo mới, và nó tồn tại không phải vì
-- thiếu một bảng mà vì có một bảng đang mang HAI nghĩa.
--
-- VẤN ĐỀ (đo được, không phải suy đoán — checklist P4 §2.2):
--   `V1__baseline.sql:1414` định nghĩa `"Session"` là phiên PHÂN TÍCH: id, userId, workspaceId,
--   ipAddress, countryCode, city, timezone, userAgent, startTime, endTime, durationSec. Không một cột
--   nào của refresh token. Nhưng F01 đã `ALTER` chính bảng đó (`V3__auth_and_session_tables.sql:3-8`)
--   để thêm refreshTokenHash/clientType/deviceInfo/createdAt/expiresAt/revokedAt, và
--   `auth/entity/Session.java` map thẳng vào `"Session"`. Từ đó một hàng `"Session"` vừa là phiên
--   đăng nhập vừa là phiên phân tích.
--
-- HẬU QUẢ NẶNG NHẤT — MỘT QUẢ MÌN ĐÃ CÀI, CHƯA NỔ:
--   `Event_sessionId_fkey` (`V1__baseline.sql:3942`) trỏ `"Event"."sessionId"` sang `"Session"(id)`
--   với **ON DELETE CASCADE**. Nghĩa là: xoá một phiên ĐĂNG NHẬP ⇒ xoá sạch mọi sự kiện PHÂN TÍCH của
--   phiên đó. Hôm nay chưa nổ vì `grep sessionRepository.delete` → 0 kết quả và `AuthCleanupScheduler`
--   chỉ dọn token/OTP/loginAttempt chứ không đụng `"Session"`. Nhưng bất kỳ ai thêm một lệnh dọn phiên
--   hết hạn — việc hoàn toàn bình thường, và `idx_session_expires_revoked` của V3 mời gọi đúng việc đó
--   — sẽ xoá lịch sử phân tích mà không hề biết. Migration này gỡ ngòi bằng cách cho `"Event"` trỏ
--   sang một bảng mà `auth` KHÔNG chạm tới.
--
-- ─────────────────────────────────────────────────────────────────────────────────────────────
-- VÌ SAO TÁCH CHỨ KHÔNG DÙNG CHUNG (phương án (b) đã bị chủ dự án loại 2026-09-05):
--   (b) rẻ nhất hôm nay và đắt nhất về sau: nó biến một FK `ON DELETE CASCADE` thành luật bất thành
--   văn "cấm DELETE trên Session" — một luật đặt ở module `auth` để bảo vệ dữ liệu của module
--   `analytics`. Luật ở một module, hậu quả ở module khác, và không có test nào bắt được người vi phạm.
--
-- ─────────────────────────────────────────────────────────────────────────────────────────────
-- KHÁC BIỆT CỘT SO VỚI BẢN "Session" GỐC — HAI THAY ĐỔI, CẢ HAI CÓ LÝ DO:
--
-- 1. `workspaceId` BỊ BỎ, thay bằng `profileId`.
--    Không phải để cho gọn. `"Session"."workspaceId"` là cột mà **KHÔNG MỘT ĐƯỜNG GHI NÀO** của hệ cũ
--    từng điền: `pingHeartbeat` (`tracking-actions.ts:115-130`) `upsert` với create block gồm đúng
--    id/userId/ipAddress/countryCode/city/startTime — không có workspaceId; đường ghi duy nhất còn lại
--    là `auth` (F01), cũng không set. Tức cột đó NULL ở 100% số hàng.
--    Hậu quả ở hệ cũ (finding `P4-26`): `getSessionTrends` lọc `session: { workspace: { profileId } }`,
--    mà một hàng có `workspaceId = NULL` thì không join ra workspace nào ⇒ **biểu đồ phiên truy cập
--    của hệ cũ luôn rỗng, từ ngày đầu**. Chép nguyên cột đó sang là chép luôn cái rỗng.
--    ✅ ĐO TRÊN NEON PROD 2026-09-06: 7921 hàng `"Session"`, **0 hàng có `workspaceId`**, 303 hàng có
--    `userId IS NULL` (chúng là lý do guard `P4-27` phải từ chối cả hàng vô chủ), `startTime` trải từ
--    2026-03-10 tới hôm nay. Đây là số lượng hàng bước 2 sẽ chép trên Neon.
--    `profileId` là trục tenant THẬT của cụm này: cả bốn hành động đọc của P4 (`getLivePresence`,
--    `getSessionTrends`, `getRecentEventLogs`, `getFrictionData`) đều scope theo `sessionProfileId`
--    của người gọi, không theo workspace. Và bên GHI (`pingHeartbeat`) biết đúng thứ đó — claim
--    `activeProfileId` trong JWT — chứ không biết workspace nào.
--    ⚠️ TIỀN LỆ NGUYÊN VĂN: `V14__auditlog_profileid.sql` thêm `profileId` vào `"AuditLog"` vì đúng lý
--    lẽ này (cột tenant sẵn có không diễn đạt được tenant thật của dòng dữ liệu). Đây là lần thứ hai,
--    không phải một quy ước mới.
--    NULLABLE, KHÔNG NOT NULL: một người chưa chọn profile vẫn gửi được nhịp tim (Giai đoạn B đã cho
--    phép — `getLivePresence` trả mảng rỗng chứ không ném lỗi). Hàng `profileId IS NULL` vì thế phải
--    tồn tại được, và phía đọc **fail closed**: nó không rơi vào kết quả của bất kỳ profile nào.
--
-- 2. KHÔNG FK sang `"Profile"`. Cùng lý lẽ V14: một vết đo lường phải sống lâu hơn thứ nó ghi lại, và
--    mọi FK tenant trong repo này đều đã phải hạ xuống `ON DELETE SET NULL` vì đúng chuyện đó. Cột này
--    là khoá thô, cùng tiền lệ `Task.workspaceId` (F05 R1) và `AuditLog.profileId` (V14).
--    `userId` thì GIỮ FK `ON DELETE SET NULL` — y nguyên `Session_userId_fkey` của baseline.
--
-- ─────────────────────────────────────────────────────────────────────────────────────────────
-- DI TRÚ DỮ LIỆU NEON — LÀM TRONG CHÍNH MIGRATION NÀY, KHÔNG PHẢI MỘT RUNBOOK CHẠY TAY:
--   Bước 2 và bước 3 dưới đây chuyển dữ liệu. Trên Testcontainers (DB trống) chúng là no-op; trên Neon
--   chúng chạy đúng một lần cùng lúc với DDL, trong CÙNG một transaction của Flyway. Chọn cách này
--   thay vì `NEON_DATA_MIGRATION_RUNBOOK.md` vì một runbook chạy tay có thể bị quên, còn FK ở bước 4
--   thì KHÔNG tha: nếu bước 3 không chạy, `ALTER TABLE ... ADD CONSTRAINT` sẽ đỏ ngay tại chỗ.
--
--   Vị ngữ nhận diện hàng phân tích: `"refreshTokenHash" IS NULL AND "expiresAt" IS NULL`. Chứng minh
--   được nó đủ chặt: đường ghi DUY NHẤT tạo hàng đăng nhập là `AuthServiceImpl:654-661`, và nó set CẢ
--   HAI cột trong cùng một builder, không nhánh nào bỏ qua. Một hàng thiếu cả hai vì thế không thể là
--   hàng đăng nhập.
--
--   ⚠️ KHÔNG XOÁ hàng đã chép khỏi `"Session"`, và đây là một tuyên bố chứ không phải một thiếu sót:
--   `DELETE` trên bảng đăng nhập với một vị ngữ sai là **đăng xuất toàn hệ thống**, đổi lấy việc dọn
--   vài hàng đã trở nên trơ. Sau bước 4, hàng cũ trong `"Session"` không còn ai đọc (auth chỉ tra theo
--   `refreshTokenHash`, và những hàng này có `refreshTokenHash IS NULL`) và không còn `"Event"` nào
--   trỏ vào — chúng vô hại. Việc dọn chúng ghi nợ ở `OPEN_ITEMS`, làm bằng một lượt riêng có backup.
--
--   ⚠️ Các cột phân tích còn sót trên `"Session"` (workspaceId, countryCode, city, timezone, startTime,
--   endTime, durationSec) KHÔNG bị DROP trong lượt này — cùng lý do: một `ALTER TABLE ... DROP COLUMN`
--   trên bảng đăng nhập là không thể lùi, và `"Session"."startTime"` đang là `NOT NULL DEFAULT
--   CURRENT_TIMESTAMP` nên đường ghi của `auth` vẫn dựa vào default đó. Từ sau migration này KHÔNG đường
--   nào GHI nghĩa phân tích vào chúng nữa, nên bảng thôi mang hai nghĩa kể từ hàng tiếp theo.
--
-- CHẠY LẠI AN TOÀN: `IF NOT EXISTS` trên mọi DDL, `ON CONFLICT DO NOTHING` trên mọi INSERT.

-- ── Bước 1: bảng mới ─────────────────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS public."AnalyticsSession"
(
    id            text                                                     NOT NULL,
    "userId"      text,
    "profileId"   text,
    "ipAddress"   text,
    "countryCode" text,
    city          text,
    timezone      text,
    "userAgent"   text,
    "startTime"   timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    "endTime"     timestamp(3) without time zone,
    "durationSec" integer,
    CONSTRAINT "AnalyticsSession_pkey" PRIMARY KEY (id),
    CONSTRAINT "AnalyticsSession_userId_fkey" FOREIGN KEY ("userId")
        REFERENCES public."User" (id) ON UPDATE CASCADE ON DELETE SET NULL
);

-- Trục đọc thật của `getSessionTrends`: lọc theo tenant, cắt theo cửa sổ thời gian, sắp tăng dần.
-- Cùng hình dạng `AuditLog_profileId_createdAt_idx` (V14) — và cũng vì cùng một lý do.
CREATE INDEX IF NOT EXISTS "AnalyticsSession_profileId_startTime_idx"
    ON public."AnalyticsSession" USING btree ("profileId", "startTime");

-- Giữ lại đối ứng của `Session_startTime_idx` (V1:3252) cho các lượt quét không theo tenant
-- (dọn dẹp theo tuổi — chưa có, nhưng đó là cột duy nhất một janitor sẽ quét).
CREATE INDEX IF NOT EXISTS "AnalyticsSession_startTime_idx"
    ON public."AnalyticsSession" USING btree ("startTime");

-- ── Bước 2: chép hàng phân tích ra khỏi bảng đăng nhập ───────────────────────────────────────
INSERT INTO public."AnalyticsSession"
    (id, "userId", "ipAddress", "countryCode", city, timezone, "userAgent", "startTime", "endTime", "durationSec")
SELECT s.id,
       s."userId",
       s."ipAddress",
       s."countryCode",
       s.city,
       s.timezone,
       s."userAgent",
       s."startTime",
       s."endTime",
       s."durationSec"
FROM public."Session" s
WHERE s."refreshTokenHash" IS NULL
  AND s."expiresAt" IS NULL
ON CONFLICT (id) DO NOTHING;

-- ── Bước 3: bắt buộc — mọi hàng đang được "Event" trỏ tới phải có mặt ở bảng mới ──────────────
-- Bước 2 dùng một vị ngữ; bước này dùng SỰ THẬT. Nếu tồn tại một hàng `"Event"` trỏ vào một hàng
-- `"Session"` mà vị ngữ ở bước 2 bỏ sót (một hàng đăng nhập bị dùng làm phiên phân tích — chính là
-- kịch bản "một hàng hai nghĩa" mà migration này đi vá), thì FK ở bước 4 sẽ đỏ. Bước này chép nốt
-- chúng để việc tách bảng không bao giờ làm mất một sự kiện nào, kể cả trong trường hợp xấu nhất.
INSERT INTO public."AnalyticsSession"
    (id, "userId", "ipAddress", "countryCode", city, timezone, "userAgent", "startTime", "endTime", "durationSec")
SELECT s.id,
       s."userId",
       s."ipAddress",
       s."countryCode",
       s.city,
       s.timezone,
       s."userAgent",
       s."startTime",
       s."endTime",
       s."durationSec"
FROM public."Session" s
WHERE s.id IN (SELECT DISTINCT e."sessionId" FROM public."Event" e)
ON CONFLICT (id) DO NOTHING;

-- ── Bước 4: gỡ ngòi cascade — "Event" thôi trỏ vào bảng đăng nhập ────────────────────────────
-- ON DELETE CASCADE được GIỮ NGUYÊN, chỉ đổi bảng đích: xoá một phiên phân tích thì sự kiện của nó
-- đi theo là đúng (chúng vô nghĩa khi không còn phiên); cái sai là xoá một phiên ĐĂNG NHẬP lại kéo
-- theo chúng.
ALTER TABLE public."Event"
    DROP CONSTRAINT IF EXISTS "Event_sessionId_fkey";

ALTER TABLE public."Event"
    ADD CONSTRAINT "Event_sessionId_fkey" FOREIGN KEY ("sessionId")
        REFERENCES public."AnalyticsSession" (id) ON UPDATE CASCADE ON DELETE CASCADE;

-- ── Bước 5: index cho đường đọc của Giai đoạn F ──────────────────────────────────────────────
-- `getRecentEventLogs` sắp giảm dần theo `createdAt` sau khi lọc theo phiên; `Event_createdAt_idx`
-- (V1:2755) đã có sẵn. Thiếu duy nhất trục "mọi sự kiện của một phiên" mà cả ba đường đọc của F đều
-- đi qua (join `Event` → `AnalyticsSession` để lấy `profileId`).
CREATE INDEX IF NOT EXISTS "Event_sessionId_idx"
    ON public."Event" USING btree ("sessionId");
