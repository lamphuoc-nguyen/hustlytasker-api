# Báo FE — BG3 · BG4 · BG5 (bán trên bảng giá, nay đã có code) — 2026-09-15

Gộp từ [`BG_PRICING_TABLE_CHECKLIST.md`](BG_PRICING_TABLE_CHECKLIST.md) §5. Nhánh `feature/velox`, **~~chưa commit~~ đã commit `2022e95` + `9aba14f`, đã lên `main` (kiểm 2026-10-29)**. Cùng khuôn
[`AF_FE_REPORT.md`](AF_FE_REPORT.md). Mọi cổng gói dưới đây chỉ có hiệu lực khi `BILLING_ENFORCEMENT_START` được đặt — riêng
**chất lượng video (BG3)** và **cửa sổ giữ dữ liệu (BG4)** đi theo gói **ngay cả trước mốc đó** (cam kết bảng giá, không phải khoá).

> **Trạng thái FE 2026-10-29:** web `origin/main` **chưa có** nút tải XLSX backup task theo tháng (BG5, §3) — `git grep`
> "monthly.xlsx" / "tasks/export" trên web `origin/main` = 0 kết quả. Các mục BG3/BG4 phía FE chưa kiểm.

## 0. Mã lỗi mới

| Mã | Tên | HTTP | Khi nào |
|---|---|---|---|
| 1359 | `EXPORT_MONTH_UNRESOLVED` | 400 | Xuất XLSX thiếu `?month` và tên workspace không có `M/YYYY` ⇒ hỏi tháng rồi gọi lại |
| 1360 | `EXPORT_TOO_LARGE` | 400 | Workspace > 20 000 task — không xuất một lần |

Mã đã có dùng thêm: `1272 BILLING_FEATURE_NOT_IN_PLAN` (Studio gọi xuất XLSX khi cưỡng chế), `1271 BILLING_LOCKED`, `1103 WORKSPACE_ACCESS_DENIED`, `429`.

## 1. BG3 — chất lượng video theo gói

- **Không có endpoint/DTO mới.** Server chọn mức encode Mux khi tạo asset: gói hiệu lực `videoQuality = UHD_4K` (Scale) ⇒ video
  tải lên **từ nay** encode/phát tới **2160p**; Studio/Agency và profile chưa có gói ⇒ 1080p.
- Hiển thị: `GET /api/v1/billing/plans` → `PlanResponse.videoQuality` (BASIC / HD_1080P / UHD_4K) đã có sẵn.
- **Asset đã tạo trước khi nâng gói không tự nâng** (Mux không re-encode) — nếu cần nói với khách: "áp dụng cho video tải lên sau khi nâng gói".
- Hạ gói: kỳ đã trả vẫn giữ mức cũ tới `effectivePlanFrom` (H24), giống mọi quyền khác.

## 2. BG4 — giữ nhật ký & thùng rác 30 / 90 / 365 ngày

- **Không có endpoint/DTO/mã lỗi mới.** Cửa sổ hiển thị lấy từ `PlanResponse.retentionDays` (Studio 30 · Agency 90 · Scale 365).
- **Thùng rác review:** file trong thùng rác tồn tại theo cửa sổ gói của profile sở hữu workspace (không gói ⇒ 30). ⚠️ **Purge thật vẫn tắt (H16)** —
  hôm nay không gì bị xoá; FE đừng hứa "tự xoá sau N ngày" cho tới khi H16 bật. `ReviewTrashResponse` chưa có `expiresAt` — nếu cần ngày hết hạn
  từng hàng thì tính `deletedAt + retentionDays` phía FE, hoặc yêu cầu thêm trường (ghi OPEN_ITEMS khi có nhu cầu).
- **Nhật ký kiểm toán (`/audit-logs`):** hàng quá cửa sổ gói biến mất **khi server đặt `AUDIT_RETENTION_MODE=EXECUTE`** (mặc định `DRY_RUN` — chưa xoá).
  Hàng đăng nhập/hệ thống không thuộc profile nào và profile không có gói: không bị xoá.
- Cửa sổ khôi phục workspace/profile đã xoá vẫn **30 ngày cố định** — màn thùng rác workspace không đổi.

## 3. BG5 — xuất XLSX backup task theo tháng (`PAYROLL_EXPORT`, Agency/Scale)

⚠️ Bảng giá ghi "xuất lương XLSX" nhưng thứ hệ cũ giao (và Java giữ nguyên) là **backup task theo tháng của một workspace** — sheet `Tasks`
15 cột (STT, Task ID, Title, Client Path `cha --> con`, Project, Assignee `username (nickname)`, Status, Type, Deadline (VN), Archived, Wage (VND),
Price (USD), Value (VND), Created (VN), Updated (VN)) + sheet `Summary`. Đặt nút ở trang payroll như hệ cũ.

| | |
|---|---|
| Endpoint | `GET /api/v1/workspaces/{workspaceId}/tasks/export/monthly.xlsx?month=YYYY-MM` |
| Quyền | Workspace **ADMIN** (MEMBER ⇒ 403 `1103`); gói có `PAYROLL_EXPORT` — Studio ⇒ 403 `1272` khi cưỡng chế; LOCKED ⇒ `1271` |
| `month` | Tuỳ chọn. Thiếu ⇒ server đọc `M/YYYY` từ tên workspace (vd "Tháng 9/2026"); không có ⇒ 400 `1359`. Sai định dạng ⇒ 400 `400` |
| Trả về | **File**, không bọc `ApiResponse`. `Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`; `Content-Disposition: attachment; filename="{ws}_{YYYY-MM}_backup.xlsx"; filename*=UTF-8''…` (ký tự cấm → `-`, khoảng trắng → `_`); `Cache-Control: private, no-store` |
| Lọc | deadline trong tháng theo **giờ VN** → không có thì `createdAt` trong tháng → không có thì **toàn bộ workspace**; sheet Summary in `Filter Basis` (`deadline` / `createdAt-fallback` / `workspace-fallback`) |
| Giới hạn | 10 lượt / 5 phút / user (429); > 20 000 task ⇒ 400 `1360` |
| Audit | Mỗi lượt ghi `task.exported` (targetType `Workspace`) — hiện ở `/audit-logs` của workspace |

Gợi ý FE: gọi bằng `fetch` với header Authorization rồi tạo `blob:` URL để tải (không mở link trần vì cần bearer); đọc tên file từ `Content-Disposition`.
