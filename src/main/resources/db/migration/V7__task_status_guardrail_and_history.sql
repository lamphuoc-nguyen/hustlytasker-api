-- F07 A? · Chốt "an toàn dữ liệu cho status" (2026-08-25) — hai việc gộp chung một migration vì cùng
-- một động lực: TaskStatusCatalog vừa lộ ra rằng .equals() trên chuỗi tiếng Việt tự do không đáng tin.
-- "Đã huỷ" (U+1EF7, dấu trên y) và "Đã hủy" (U+1EE7, dấu trên u) là HAI CHUỖI KHÁC NHAU trông y hệt
-- nhau, và trước migration này DB không hề ngăn cản việc ghi thêm biến thể thứ ba/tư/năm. F07 sắp bắt
-- đầu GHI 6 giá trị Review (A2-A7) lần đầu tiên vào đúng cột này — đây là thời điểm cuối cùng để khoá
-- lại trước khi có thêm dữ liệu thật dựa trên một giá trị sai chính tả.
--
-- CHỌN KHÔNG đổi Task.status thành Postgres enum (khác ReviewPipelineStatus/ReviewState của F06):
-- cột này đã được so sánh bằng String literal xuyên suốt F02-F06 (TaskStatusCatalog, mọi JPQL, mọi
-- CAS query), và một số giá trị legacy (ASSIGNED_LEGACY) phải tiếp tục ĐỌC được dù không code path
-- nào ghi ra nữa — enum Postgres không cho một giá trị "đã nghỉ hưu, chỉ đọc, không ghi thêm" dễ dàng
-- như CHECK constraint. Đổi sang enum là một migration hệ thống riêng, chạm mọi module đã build, và
-- không phải việc F07 cần để bắt đầu ghi 6 giá trị mới. CHECK constraint lấy được ~90% độ an toàn
-- (không thể insert một biến thể sai chính tả) với rủi ro gần bằng không.

-- Bước 1: chuẩn hoá đúng 1 row di sản (hệ Next.js cũ) về chính tả mà TOÀN BỘ code hiện tại dùng.
-- Sau bước này, "Đã hủy" không còn tồn tại trong DB — không cần CHECK phải nhân nhượng cho nó.
UPDATE "Task" SET status = 'Đã huỷ' WHERE status = 'Đã hủy';

-- Bước 2: khoá cột status vào đúng 14 giá trị đã biết (TaskStatusCatalog.VALID). Một dòng UPDATE
-- không đổi status (chỉ đổi cột khác) vẫn bị Postgres đối chiếu lại CHECK trên TOÀN BỘ row, nên
-- 'Đã nhận task' (ASSIGNED_LEGACY, không ai ghi mới nhưng row cũ vẫn còn) BẮT BUỘC có mặt ở đây —
-- thiếu nó thì sửa một field bất kỳ của một task cũ mang status này sẽ bất ngờ bị Postgres từ chối.
-- NOT VALID, cố ý: `SELECT DISTINCT status FROM "Task"` trên prod (2026-08-25) còn trả về
-- status='HIDDEN', n=1 — KHÔNG khớp bất kỳ giá trị nào trong 14 hằng số của TaskStatusCatalog, và
-- không ai xác nhận nó nghĩa là gì (rác test lọt vào prod? một khái niệm cũ hoàn toàn khác?). ADD
-- CONSTRAINT thường sẽ quét lại MỌI row hiện có ngay lúc thêm ràng buộc và THẤT BẠI vì đúng row đó —
-- chặn luôn cả CHECK lẫn TaskStatusHistory bên dưới, cùng một migration. `NOT VALID` bỏ qua bước quét
-- ngược đó nhưng KHÔNG làm yếu đi mục tiêu chính: nó vẫn có hiệu lực đầy đủ với MỌI INSERT/UPDATE kể
-- từ đây — đúng thứ F07 cần để 6 giá trị Review mới không bao giờ bị ghi sai chính tả. Sau khi có ai
-- đó xác nhận 'HIDDEN' là gì (sửa thành giá trị đúng, hoặc thêm hẳn vào VALID như một trạng thái thật
-- sự tồn tại), chạy `ALTER TABLE "Task" VALIDATE CONSTRAINT task_status_known_value;` trong một
-- migration riêng để khoá nốt phần lịch sử — KHÔNG đoán và tự thêm 'HIDDEN' vào danh sách dưới đây.
ALTER TABLE "Task" ADD CONSTRAINT task_status_known_value CHECK (status IN (
    'Đang đợi giao', 'Nhận task', 'Đang thực hiện', 'Revision', 'Quá hạn', 'Hoàn tất', 'Đã huỷ',
    'Đã nhận task',
    'Đã nộp video (nội bộ)', 'Đang sửa feedback (nội bộ)', 'Đã sửa feedback (nội bộ)',
    'Đã gửi video (khách)', 'Đã nhận feedback (khách)', 'Đã sửa feedback (khách)'
)) NOT VALID;

-- F07 quyết định lịch sử status: bảng RIÊNG, không dùng ReviewActivity (jsonb tự do, không đủ chặt
-- cho một audit trail mà F13 · Payroll gián tiếp phụ thuộc vào qua COMPLETED) và không dùng AuditLog
-- (log bảo mật — trộn lịch sử nghiệp vụ vào đó làm loãng cả hai). Insert-only, không có đường
-- UPDATE/DELETE nào trong ứng dụng — immutable đúng nghĩa audit trail.
CREATE TABLE "TaskStatusHistory"
(
    id                       text                                    NOT NULL,
    "taskId"                 text                                    NOT NULL,
    "fromStatus"             text,
    "toStatus"               text                                    NOT NULL,
    -- KHÔNG có FK trên actor — đúng khuôn ReviewActivity.actorUserId: một audit trail phải sống sót
    -- qua việc xoá tài khoản người thực hiện, không được cascade mất theo hay bị chặn xoá vì nó.
    "changedByUserId"        text,
    "changedByGuestSessionId" text,
    -- 'INTERNAL' | 'GUEST' | 'SYSTEM' — định danh ASCII như ReviewActivity.type, KHÔNG dịch sang
    -- tiếng Việt: đây là mã máy đọc, không phải nhãn hiển thị, nên không mắc lại đúng lớp lỗi vừa vá.
    source                   text                                    NOT NULL,
    reason                   text,
    "createdAt"              timestamp(3) without time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT "TaskStatusHistory_pkey" PRIMARY KEY (id),
    CONSTRAINT "TaskStatusHistory_taskId_fkey" FOREIGN KEY ("taskId")
        REFERENCES "Task" (id) ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT "TaskStatusHistory_changedByGuestSessionId_fkey" FOREIGN KEY ("changedByGuestSessionId")
        REFERENCES "GuestSession" (id) ON UPDATE CASCADE ON DELETE SET NULL,
    CONSTRAINT task_status_history_source_known_value CHECK (source IN ('INTERNAL', 'GUEST', 'SYSTEM'))
);

CREATE INDEX "TaskStatusHistory_taskId_createdAt_idx" ON "TaskStatusHistory" USING btree ("taskId", "createdAt");
