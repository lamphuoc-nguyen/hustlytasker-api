-- F08-6 (2026-08-26) — GuestSession.expiresAt.
--
-- Quyết định sản phẩm của user, vòng review 5, hai vế tách rời nhau:
--   (a) KHÔNG dedup theo (shareLinkId, email) — mỗi lần khách nhập danh tính vẫn tạo một session mới,
--       giữ nguyên hành vi app Next.js cũ. Không có gì trong migration này cho vế đó, cố ý.
--   (b) Token guest PHẢI có hạn — đó là cột dưới đây. Trước đó token sống vĩnh viễn: bảng gốc
--       (V1__baseline.sql:772) không có cột nào cho hạn, nên một link /r/ bị chuyển tay là một danh
--       tính khách dùng được mãi mãi.
--
-- Đây là "thêm một khái niệm schema gốc không có", tức đúng loại thay đổi mà §1.1 của PROJECT_STATE
-- cấm tự quyết. Nó vào được vì user đã quyết tường minh, không phải vì nó có vẻ an toàn hơn.

ALTER TABLE "GuestSession" ADD COLUMN "expiresAt" timestamp(3) without time zone;

-- Backfill trước khi đặt NOT NULL. 30 ngày kể từ firstSeenAt = đúng luật áp cho hàng mới
-- (app.review.share.guest-session-ttl-days), nên hàng cũ và hàng mới không sống theo 2 luật khác nhau.
-- Thực tế F08 chưa từng chạy production nên tập này gần như chắc chắn rỗng; câu lệnh vẫn phải có, vì
-- "gần như chắc chắn rỗng" không phải là một ràng buộc.
UPDATE "GuestSession" SET "expiresAt" = "firstSeenAt" + interval '30 days' WHERE "expiresAt" IS NULL;

ALTER TABLE "GuestSession" ALTER COLUMN "expiresAt" SET NOT NULL;

-- CỐ Ý KHÔNG có index trên "expiresAt", khác hẳn ShareLinkUnlock_expiresAt_idx của V8.
--
-- Index đó tồn tại để một janitor quét và XOÁ. Ở đây KHÔNG có janitor nào, và không được có, vì hai
-- khoá ngoại trong chính V1__baseline.sql biến việc xoá một GuestSession thành thao tác phá dữ liệu:
--
--   CommentReaction_guestSessionId_fkey  ON DELETE CASCADE   (V1:3838)
--       -> xoá session sẽ xoá luôn reaction của khách, im lặng.
--   ReviewComment_guestSessionId_fkey    ON DELETE SET NULL  (V1:4358)
--       -> đặt guestSessionId = NULL trong khi authorId cũng NULL sẽ VI PHẠM
--          comment_author_xor CHECK ((authorId IS NULL) <> (guestSessionId IS NULL))  (V1:1295)
--          => câu DELETE sẽ NỔ ngay khi Giai đoạn C có comment khách đầu tiên.
--
-- Nói cách khác: GuestSession không phải rác để dọn, nó là BẢN GHI TÁC GIẢ của comment và quyết định
-- duyệt. Hạn ở đây chỉ có nghĩa "token thôi dùng được" (ép ở resolveGuestForWrite), không có nghĩa
-- "hàng này biến mất". Nếu sau này thật sự cần dọn, phải quyết trước: comment của một khách hết hạn
-- hiển thị tên ai — và đó là câu hỏi của Giai đoạn C, không phải của một job dọn rác.
