-- F08 D0 · A12 — cho phép một GuestSubscription ở trạng thái CHỜ XÁC MINH.
--
-- Quyết định của user, 2026-08-26. Nó là một lựa chọn CHẶT HƠN cả hệ cũ, và là một departure có ý
-- thức khỏi schema di sản — ghi rõ ở đây vì §1.1 nói port này không được đổi hành vi người dùng, nên
-- mọi chỗ nó CỐ Ý đổi phải nêu lý do.
--
-- Vấn đề: sequence msg#49 gọi subscribeGuestOnDecision(email, assetId) ngay khi khách bấm duyệt /
-- yêu cầu sửa. Nhưng "verifiedAt" là NOT NULL, tức bảng này KHÔNG CÓ CHỖ cho một đăng ký chưa xác
-- minh — theo nghĩa đen, một dòng chỉ tồn tại được sau khi PIN đã xong. Hai cách đọc đều dở nếu giữ
-- nguyên cột:
--   (a) coi cú bấm quyết định là đã xác minh -> ghi thẳng verifiedAt. Hệ cũ nhiều khả năng làm vậy,
--       nhưng nó biến một hành động (duyệt video) thành một sự đồng ý nhận email mà khách không hề
--       bấm nút nào để đồng ý.
--   (b) không tạo dòng nào cho tới khi PIN xong -> msg#49 thành no-op, tức xoá một bước của diagram.
-- User chọn đường thứ ba: làm cột nullable để trạng thái "pending" tồn tại được thật, và double
-- opt-in trở thành double opt-in đúng nghĩa.
--
-- Sau migration này:
--   verifiedAt IS NULL      -> đã tạo do một quyết định (msg#49), ĐANG CHỜ PIN. KHÔNG được nhận email.
--   verifiedAt IS NOT NULL  -> đã xác minh bằng verifyGuestPin. Đây mới là tập nhận notifyGuestsOfAsset
--                              (A11: "verified subscribers only"), cùng với unsubscribedAt IS NULL.
--
-- KHÔNG có backfill: nới NOT NULL không đụng gì tới dòng cũ (mọi dòng đang tồn tại đều đã có giá trị,
-- và chúng vẫn đúng nghĩa "đã xác minh"). Recon A15 báo bảng RỖNG ở DB local — nhưng đó là DB
-- schema-only, KHÔNG phải bản import di sản (xem §5.6 của checklist). Chạy lại §2 query 1 trên DB
-- thật trước khi apply, đúng cảnh báo đã đứng sẵn ở đó.
--
-- Một chiều duy nhất: DROP NOT NULL an toàn tuyệt đối để chạy lại; đảo ngược (thêm lại NOT NULL) thì
-- KHÔNG, vì lúc đó có thể đã có dòng pending thật. Nếu cần rollback, phải xoá/verify chúng trước.

ALTER TABLE public."GuestSubscription"
    ALTER COLUMN "verifiedAt" DROP NOT NULL;

-- Tập mà A11 cho phép gửi email — index một phần vì đó là câu truy vấn nóng duy nhất trên bảng này
-- (notifyGuestsOfAsset chạy mỗi lần có version mới gửi khách / mỗi quyết định), và vì nó loại luôn
-- các dòng pending lẫn dòng đã huỷ đăng ký khỏi index thay vì lọc chúng sau khi đọc.
CREATE INDEX IF NOT EXISTS guest_subscription_active_recipients_idx
    ON public."GuestSubscription" ("assetId")
    WHERE "verifiedAt" IS NOT NULL AND "unsubscribedAt" IS NULL;
