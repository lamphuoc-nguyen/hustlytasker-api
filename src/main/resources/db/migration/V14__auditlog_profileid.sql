-- P7 D11 / Q-P7-6 — `AuditLog` nhận cột `profileId`.
--
-- VÌ SAO CẦN: bảng này có `workspaceId` (nullable) và KHÔNG có gì khác để nói một dòng audit thuộc về
-- tenant nào. Nhưng 5 trong 15 điểm ghi audit đang chạy truyền `workspaceId = null` một cách hợp lệ, vì
-- hành động của chúng ở CẤP PROFILE chứ không thuộc đúng một workspace:
--   BillingProfileServiceImpl:114 (BillingProfile), BonusConfigServiceImpl:68 (BonusConfig),
--   ClientShareLinkAdminServiceImpl:52/:67/:88 (ClientShareLink — tạo / thu hồi / đặt-xoá mật khẩu).
-- Cả ba entity đích đều tự ghi trong javadoc rằng chúng khoá theo `profileId`, KHÔNG có `workspaceId`.
-- Hệ quả trước migration này: một endpoint đọc audit scope theo workspace — thứ DUY NHẤT class/sequence
-- diagram P7 vẽ — sẽ KHÔNG BAO GIỜ hiển thị 5 loại dòng đó. Khoảng một phần ba vết audit vô hình với
-- chính người có quyền xem chúng. Ghi đầy đủ ở HISTORY_CODE_REVIEWS §13.2 (P7-2) và §13.9 (P7-9).
--
-- VÌ SAO LÀ MỘT CỘT, KHÔNG PHẢI MỘT PHÉP JOIN:
--   - Suy `profileId` ra từ `targetId` là làm được (ba bảng đích đều có cột đó), nhưng cần BA nhánh join
--     ở BA module khác nhau, và `portal` sẽ phải khai cạnh mới sang `finance`/`payroll` — rủi ro đóng
--     vòng mà Spring Modulith từ chối thẳng. Tệ hơn: một action `workspaceId = null` THỨ TƯ thêm sau sẽ
--     lại âm thầm biến mất khỏi trang audit, tức cách vá đó tự đặt lại đúng cái bẫy nó đi vá. Không phải
--     giả thuyết — H7 (2026-09-03) vừa thêm hai action như vậy.
--   - Scope theo `actorUserId` thuộc thành viên profile thì scope theo AI LÀM chứ không theo THUỘC TENANT
--     NÀO: một user ở hai profile sẽ để admin profile X đọc được việc người đó làm cho profile Y — rò dữ
--     liệu xuyên tenant, đúng thứ `WorkspaceScopedRepositoryTest` được dựng ra để chặn.
--
-- ĐÂY KHÔNG PHẢI QUY ƯỚC MỚI: `ErrorLog` (V1__baseline.sql:722) đã mang CẢ `workspaceId` LẪN `profileId`
-- ngay từ baseline. Migration này chỉ đưa `AuditLog` về cùng lối với bảng anh em của nó — cùng lập luận
-- mà V12 đã dùng khi kéo `workspaceId` về chung một lối với hai FK anh em của nó.
--
-- NULLABLE, KHÔNG NOT NULL: 7 trong 15 điểm ghi chỉ cầm `workspaceId` và phải resolve ngược qua
-- `Workspace.profileId` — cột ĐÓ cũng nullable (lỗ hổng đã ghi ở F13 D9 / F14 §0). Ép NOT NULL ở đây sẽ
-- biến một dữ liệu thiếu thành một exception làm ROLLBACK hành động nghiệp vụ, tức đúng thứ P7-8 đang
-- nói là sai. Nhánh thiếu ghi `null` và đi tiếp; phía đọc fail closed — dòng `profileId IS NULL` không
-- rơi vào kết quả profile-scoped của bất kỳ profile nào (test E7 ghim điều này).
--
-- KHÔNG FK sang "Profile": `workspaceId`/`actorUserId`/`userId` đều là FK, nhưng cả ba đã phải hạ xuống
-- SET NULL (hai từ baseline, một từ V12) chính vì một vết audit phải sống lâu hơn thứ nó ghi lại. Thêm
-- một FK nữa rồi lại phải SET NULL nó là đi đúng vòng đó lần thứ tư. Cột này là khoá thô, cùng tiền lệ
-- `Task.workspaceId` (F05 R1) và `ClientShareLink.profileId`.
--
-- KHÔNG BACKFILL, và đó là một tuyên bố chứ không phải một thiếu sót: dòng audit ghi trước hôm nay không
-- có đường nào truy ngược ra profile cho những `targetType` không tự mang thông tin đó, và giả vờ suy
-- được sẽ tạo ra dữ liệu sai trong chính bảng mà cả điểm tồn tại là đáng tin. Chúng ở lại `profileId
-- IS NULL` vĩnh viễn. Cùng lý do V12 không backfill.
--
-- CHẠY LẠI AN TOÀN: IF NOT EXISTS trên cả cột lẫn index.

ALTER TABLE public."AuditLog"
    ADD COLUMN IF NOT EXISTS "profileId" text;

-- Đối xứng với "AuditLog_workspaceId_createdAt_idx" (V1__baseline.sql:2552): trục đọc thứ hai có cùng
-- hình dạng truy vấn với trục thứ nhất — lọc theo tenant, sắp theo thời gian giảm dần, phân trang.
CREATE INDEX IF NOT EXISTS "AuditLog_profileId_createdAt_idx"
    ON public."AuditLog" USING btree ("profileId", "createdAt");
