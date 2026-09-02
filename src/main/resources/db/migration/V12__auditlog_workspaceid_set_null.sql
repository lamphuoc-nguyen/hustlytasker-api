-- F16 G6 / D7 — `AuditLog_workspaceId_fkey`: ON DELETE CASCADE  ->  ON DELETE SET NULL.
--
-- ĐÂY LÀ LỖ HỔNG NGHIÊM TRỌNG NHẤT F16 tìm thấy, và nó KHÔNG do F16 tạo ra: FK này đã là CASCADE từ
-- `V1__baseline.sql:3726`, tức từ hệ Next.js cũ. Hệ quả, đúng theo nghĩa đen: **hard-delete một
-- Workspace sẽ xoá sạch mọi dòng AuditLog của workspace đó**. Vết audit của những hành động không
-- hoàn tác được (`payroll.payment_confirmed`, `finance.payment_recorded`, `crm.*` — 8 call site đã
-- ship) biến mất cùng lúc với thứ mà chúng ghi lại, im lặng, không lỗi nào được ném.
--
-- Class diagram của F16 vẽ đúng annotation cảnh báo điều này — `AuditLog: workspaceId SYSTEM khi cron`
-- — nhưng annotation đó dễ đọc lướt qua. Sequence msg#25 còn vẽ thẳng thứ tự "audit ... RỒI
-- workspace.delete cascade": làm đúng như vẽ thì dòng audit vừa ghi bị chính câu lệnh kế tiếp xoá.
-- Code hiện tại chỉ thoát bẫy này do TÌNH CỜ (`WorkspaceServiceImpl.hardDeleteExpiredWorkspaces` ghi
-- ra SLF4J chứ chưa ghi bảng) — và F16 D7 sắp thêm đúng cái ghi bảng đó. Nên migration này phải
-- LANDING TRƯỚC lượt ghi ấy, không phải sau.
--
-- VÌ SAO `SET NULL` CHỨ KHÔNG PHẢI `RESTRICT`:
--   - RESTRICT sẽ làm cron hard-delete NGỪNG XOÁ ĐƯỢC bất kỳ workspace nào từng có dòng audit — tức
--     đổi hành vi người dùng (workspace hết 30 ngày mà vẫn không biến mất), thứ §1.1 cấm.
--   - SET NULL giữ nguyên dòng audit và để `action`/`targetType`/`targetId` tiếp tục tự mô tả: đã
--     kiểm chứng `action` ("payroll.payment_confirmed", "workspace.hard_deleted", ...) và
--     `targetId` không phụ thuộc `workspaceId` để đọc được. Cột này vốn đã NULLABLE và
--     `AuditLogService.record` đã ghi rõ tham số đó nullable — không có code nào giả định nó khác null.
--   - `AuditLog_actorUserId_fkey`/`AuditLog_userId_fkey` đã là SET NULL sẵn từ baseline. Migration này
--     làm cho cột thứ ba đi cùng một lối, chứ không phát minh ra một quy ước mới.
--
-- KHÔNG có backfill và không cần: migration này chỉ đổi hành vi của những lần XOÁ TƯƠNG LAI. Mọi dòng
-- audit đã bị CASCADE cuốn đi trước hôm nay thì đã mất rồi — không có bản sao nào để dựng lại, và đó
-- chính là chỗ để nói thẳng rằng thiệt hại quá khứ là không đo được.
--
-- CHẠY LẠI AN TOÀN: DROP ... IF EXISTS rồi ADD lại. Đảo ngược được (đổi SET NULL về CASCADE) nhưng
-- đừng — xem OPEN_ITEMS G6.

ALTER TABLE public."AuditLog"
    DROP CONSTRAINT IF EXISTS "AuditLog_workspaceId_fkey";

ALTER TABLE public."AuditLog"
    ADD CONSTRAINT "AuditLog_workspaceId_fkey"
    FOREIGN KEY ("workspaceId") REFERENCES public."Workspace"(id)
    ON UPDATE CASCADE ON DELETE SET NULL;
