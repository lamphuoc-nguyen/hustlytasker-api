-- SQL_AUDIT_FIX_CHECKLIST F2 (OPEN_ITEMS N83, Q-SQL-2 = (a), 2026-10-29) — trạng thái FAILED cho task project file.
--
-- complete kiểm lại trần dung lượng bằng kích thước THẬT của object (initiate chỉ có số khai). Vượt trần ⇒ object bị xoá khỏi R2
-- và dòng thành FAILED (không xoá dòng: URL PUT còn sống tới hết hạn — N104 — nên một lượt PUT lại không được hồi sinh nó). Mọi
-- chỗ đọc (danh sách, tải xuống, usage, đếm MAX_FILES_PER_TASK) đều lọc status = 'READY' ⇒ dòng FAILED tự bị loại.
-- "HqItemFile".status không có CHECK nên không cần migration.
--
-- Rollback (tay): UPDATE "TaskProjectFile" SET status = 'PENDING' WHERE status = 'FAILED';
--                 ALTER TABLE "TaskProjectFile" DROP CONSTRAINT "TaskProjectFile_status_check",
--                     ADD CONSTRAINT "TaskProjectFile_status_check" CHECK (status IN ('PENDING', 'READY'));
--                 DELETE FROM flyway_schema_history WHERE version = '106';

SET LOCAL lock_timeout = '10s';

ALTER TABLE "TaskProjectFile" DROP CONSTRAINT IF EXISTS "TaskProjectFile_status_check";
ALTER TABLE "TaskProjectFile" ADD CONSTRAINT "TaskProjectFile_status_check" CHECK (status IN ('PENDING', 'READY', 'FAILED'));
