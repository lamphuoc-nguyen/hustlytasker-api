-- AF E2 (OPEN_ITEMS N48 (2), Q-AF-1 = (a), D-AF-17 chốt 2026-09-14): role của tài khoản NGAY TRƯỚC khi ADMIN hệ thống khoá nó.
--
-- "User" không có cột nào giữ điều này (V1), và luồng mở khoá hệ cũ bắt admin tự chọn lại role (reactivateUser). Lệnh khoá ghi
-- role hiện tại vào đây trong CÙNG câu UPDATE đổi role sang LOCKED (UserRepository.lockIfLockable) — không có khoảnh khắc nào
-- hàng đã LOCKED mà chưa nhớ role gốc. Mở khoá trả về đúng role này rồi đặt lại NULL.
-- NULL trên một hàng LOCKED = bị khoá NGOÀI endpoint (vd. script deactivate-legacy-client-accounts.ts của hệ cũ) ⇒ admin phải
-- chọn role lúc mở khoá (1346). Không index: chỉ đọc theo khoá chính.
ALTER TABLE "User" ADD COLUMN "roleBeforeLock" public."UserRole";
