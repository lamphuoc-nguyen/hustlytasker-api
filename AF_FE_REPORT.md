# Báo FE gộp — mọi thay đổi hành vi + endpoint mới của AF (Audit Follow-up), 2026-09-13 → 2026-09-15

> **Nguồn:** `AUDIT_FOLLOWUP_CHECKLIST.md` (mục "Báo FE" của từng giai đoạn B6 · C · D6 · E6 · F7 · G6) + `OPEN_ITEMS.md` N42 + merge
> `feature/payroll-lock-impersonation-review-status` (2026-09-15). File này gom lại một chỗ cho FE; lệch nhau thì checklist đúng.
> Backend nằm trên nhánh `feature/velox` (commit cuối `af1c8cb`, chưa push). Mọi mã lỗi bên dưới là `code` trong body
> `ApiResponse` chuẩn; HTTP status ghi kèm khi khác 400.
>
> **Trạng thái FE 2026-10-29 (kiểm lướt bằng `git grep` trên web `origin/main`):** **đã có** — price-templates,
> cross-team-access, `tasks/bulk`, payment-qr, xử lý `impersonator`. **Chưa có** — quản trị user hệ thống
> (`/admin/users` lock / unlock / password-reset), pricing-rules + quote, ownership-transfer, assignee-suggestion,
> last-task-note. Chỉ kiểm có/không lời gọi, chưa kiểm từng mã lỗi bên dưới.
>
> ⚠️ **Đổi số sau khi merge 2026-09-15 (so với "Báo FE" E6 trong checklist):** đóng vai một ADMIN hệ thống nay trả **403/1358**
> `IMPERSONATE_TARGET_ADMIN`, không còn 400/1251; message của 1251 trở lại "Tài khoản này đang bị khóa, không thể đóng vai".
> Nhánh payroll đặt các mã 1343–1346 cho bốn lỗi mới của mình — đã đổi thành **1355–1358** vì 1343–1346 thuộc AF D/E. FE nào dựng
> theo nhánh payroll gốc phải đổi số.

## 0. Bảng mã mới của AF (tra nhanh)

| Mã | Tên | HTTP | Xuất hiện ở |
|---|---|---|---|
| 1339 | `REVIEW_UPLOAD_SIZE_MISMATCH` | 400 | complete upload review: kích thước thật ≠ số khai |
| 1340 | `BILLING_TRIAL_ALREADY_USED` | 400 | start trial lần hai (theo **user**, mọi profile) |
| 1341 | `REVIEW_PREVIEW_PENDING` | 409 | khách xem ảnh, preview đang tạo |
| 1342 | `REVIEW_PREVIEW_UNAVAILABLE` | 409 | khách xem ảnh, preview không tạo được |
| 1343 | `PROFILE_ROLE_CHANGE_NOT_ALLOWED` | 400 | đổi role profile / chuyển quyền sở hữu: đích là OWNER/CLIENT/chính mình |
| 1344 | `PROFILE_MEMBERSHIP_CONFLICT` | 409 | đổi role / chuyển quyền / E4 đụng thao tác đồng thời |
| 1345 | `USER_ADMIN_TARGET_PROTECTED` | 403 | admin khoá một ADMIN hệ thống (kể cả chính mình) |
| 1346 | `USER_UNLOCK_ROLE_REQUIRED` | 400 | mở khoá tài khoản không biết role trước khi khoá |
| 1347 | `USER_PASSWORD_RESET_UNAVAILABLE` | 409 | gửi OTP hộ: đích đang khoá / không có email |
| 1348 | `TASK_ASSIGNEE_ALREADY_PAID` | 400 | sửa tiền task khi assignee đã được trả lương kỳ này |
| 1349 | `PRICING_RULE_NOT_FOUND` | 404 | bảng giá không có / của workspace khác |
| 1350 | `PRICING_RULE_CONFIG_INVALID` | 400 | `config` sai (message chỉ tới khoá sai) |
| 1351 | `PRICING_RULE_DEFAULT_CONFLICT` | 409 | hai lượt đặt default song song |
| 1352 | `PRICE_TEMPLATE_NOT_FOUND` | 404 | mẫu giá không có |
| 1353 | `PRICE_TEMPLATE_LIMIT_REACHED` | 400 | mẫu giá thứ 16 |
| 1354 | `PRICING_QUOTE_DURATION_REQUIRED` | 400 | quote per_minute/tiered thiếu `durationSeconds > 0` |
| 1355 | `PAYROLL_CYCLE_NOT_LOCKED` | 400 | xác nhận thanh toán khi kỳ chưa khoá (nhánh payroll) |
| 1356 | `PAYROLL_BONUS_MISMATCH` | 400 | `bonus` gửi lên ≠ `MonthlyBonus` đã tính (nhánh payroll) |
| 1357 | `PAYROLL_HAS_PAYMENTS` | 400 | tính lại / hoàn thưởng (mở khoá) khi kỳ còn thanh toán (nhánh payroll) |
| 1358 | `IMPERSONATE_TARGET_ADMIN` | 403 | đóng vai một ADMIN hệ thống |

Mã cũ đổi nghĩa/phạm vi: **1102** (Profile ADMIN/OWNER — nay chặn thêm 16 đường ghi cấp profile, mời OWNER), **1117** (trả lương
người ngoài workspace), **1149** (ảnh ngoài allowlist / byte không phải ảnh — 415), **1145** (thao tác phiên upload của người khác —
404), **1197** (sửa tiền task khi kỳ đã chốt thưởng), **1251** (chỉ còn nghĩa "đích đang bị khoá"), **1270/1271** (GRACE/LOCKED — phủ
thêm 27 đường ghi + toàn bộ đọc phía nhân viên ngoài allowlist), **1272** (thêm ANALYTICS ×7, VELOX cho bảng giá/helper),
**1273/1274/1275** (đếm lại ghế pool, usage tính cả thùng rác + ảnh đính kèm), **1338** (ADMIN đụng OWNER), **1003/1005** (LOCKED bị
đá ở login/refresh).

## 1. Gói, hạn mức, khoá (AF A — N43/N44/N29)

Chỉ có hiệu lực khi `BILLING_ENFORCEMENT_START` được đặt; hôm nay biến này trống.

- **Complete upload review so kích thước thật:** khai `sizeBytes` rồi PUT khác số ⇒ **400/1339**, version FAILED, object bị xoá,
  phiên đóng — complete lại ⇒ 1146. Multipart cũng so sau ghép. FE: gửi đúng `sizeBytes` của file; lỗi này = "tải lại file".
- **Object phục vụ nằm trên key cuối** (`…/final/…`): URL PUT không chạm được bản đã READY. FE không đổi gì (URL đều do server ký).
- **Usage đếm cả workspace trong thùng rác** (và SUSPENDED): bỏ workspace vào thùng rác không còn giải phóng dung lượng/hoá đơn ⇒
  `initiate upload` / lập hoá đơn có thể trả **1274/1275** sớm hơn trước. Version review trong thùng rác vẫn không tính.
- **Ghế pool đếm lại cả pool** khi gắn profile vào pool ⇒ **1273** nếu tổng vượt, rollback cả lượt.
- **Trial một lần mỗi user** (mọi profile họ sở hữu): lần hai ⇒ **400/1340**, không có thuê bao nửa chừng.
- **Ảnh đính kèm comment tính dung lượng:** `initiate attachment` phía nhân viên qua cổng dung lượng (**1274**); claim kiểm lại
  bằng số thật. Khách qua link `/r/` cố ý **không** nhận `BILLING_*` (vẫn đếm vào usage của studio; chặn ở 10 MB × rate limit).
- **`ANALYTICS` gate màn KPI:** Studio gọi `/analytics`, `/leaderboard` (5 + 2 đường) ⇒ **1272**. Agency trở lên qua.
- **`PAYROLL_FULL` gate mọi đường lương** (bảng lương, khoá kỳ, hoàn thưởng, xác nhận/hoàn thanh toán, đọc/sửa cấu hình thưởng):
  LOCKED ⇒ **1271**; GRACE: đọc qua, ghi ⇒ **1270**. Mọi gói trả phí có PAYROLL_FULL nên gate tính năng chỉ nổ khi LOCKED.
- **Khoá ghi phủ 27 đường còn hở** (GRACE ⇒ **1270**, LOCKED ⇒ **1271**): rollover, khôi phục workspace/profile, tag ×4, nhận/trả
  task chợ, comment task ×7, từ chối client request, hồ sơ thanh toán ×3, lịch rảnh ×5, bắt đầu nối integration. Accept lời mời khi
  LOCKED nay ⇒ **1271** (trước 1273). Vẫn mở: đánh dấu đã đọc, gỡ integration, callback OAuth (trả `error(provider)` thay vì ném).
- **LOCKED khoá app nhân viên** (Q-AF-7 = (b)): mọi đọc phía nhân viên ⇒ **1271** trừ allowlist: `/api/auth/**` · `/api/v1/users/me/**`
  · `/api/v1/profiles/me`, `/select`, `/trash` · `/api/v1/profiles/{p}/billing/**` (kể cả `entitlements`, `usage`) ·
  `/api/v1/notifications/**` · `/api/v1/invitations/me` + `decline` · `/api/v1/workspaces/landing` · `/api/v1/profiles/{p}/workspaces` ·
  review chỉ-đọc (`review/tree`, `folders/{id}/children`, `folders/{id}/manifest`, `versions/{id}/download-url`, `assets/{id}/versions`)
  · finance chỉ-đọc (`GET …/finance/invoices`, PDF hoá đơn). **Cổng khách + link `/r/` vẫn chạy 200.** ACTIVE/GRACE đọc như thường.
  FE: khi profile LOCKED, chỉ dựng trang gói/thanh toán + tải dữ liệu; chữ trên UI/email là "khoá, chỉ còn thanh toán", không
  phải "chỉ-đọc" (GRACE mới là chỉ-đọc 30 ngày).

## 2. Ghi dữ liệu cấp profile đòi Profile ADMIN (AF B — N46)

- Workspace ADMIN **không** có Profile ADMIN nay nhận **403/1102** ở: tạo/sửa/xoá hồ sơ thanh toán (×3); mọi GHI CRM (tạo, đổi tên,
  bật nhận yêu cầu, kéo-thả/sắp xếp/đổi cha, xoá, khôi phục, xoá vĩnh viễn — ×9); lương (tính/hoàn thưởng, xác nhận/hoàn thanh toán
  — ×4). Màn ĐỌC không đổi (vẫn Workspace ADMIN). FE: ẩn/khoá nút theo `ProfileRole`, không theo role workspace.
- Xác nhận lương cho user không thuộc workspace ⇒ **404/1117**.
- **Rollover:** người bấm là ADMIN nay nhận ADMIN ở workspace mới (không còn OWNER); mọi OWNER nguồn được chép; một OWNER nguồn
  đã sở hữu 10 workspace ⇒ **400/1108** dù người bấm không phải người đó.

## 3. Media review (AF C — N45)

- Initiate ảnh ngoài allowlist (SVG, ICO, PSD…) ⇒ **415/1149**. Allowlist = JPEG (`image/jpg`/`image/pjpeg` được nhận, lưu
  `image/jpeg`), PNG, GIF, WebP, BMP, TIFF, AVIF, HEIC/HEIF.
- Complete mà byte thật không phải ảnh ⇒ **415/1149**, version FAILED — tải lại file khác.
- Complete/abort/poll phiên upload của người khác (không phải workspace ADMIN) ⇒ **404/1145**.
- **Khách `view-url` ảnh:** không tải được bản đó (link tắt tải, hoặc "chỉ tải khi đã duyệt" + bản chưa duyệt) ⇒ nhận preview
  `mimeType: image/webp` ≤ 1600px; **409/1341** ⇒ hiện "đang chuẩn bị", thử lại sau vài giây; **409/1342** ⇒ hiện "không xem trước
  được, nhờ studio bật tải". Nhân viên vẫn xem bản gốc.
- URL xem ký sẵn `response-content-type` (kể cả `/raw` ảnh đính kèm và portal) — FE không đổi gì.

## 4. Membership workspace/profile (AF D — N48 (1))

- `PATCH /api/v1/workspaces/{workspaceId}` `{name}` ⇒ `WorkspaceResponse`. 1103 không phải ADMIN/thành viên · 1107 trùng tên với
  workspace ACTIVE khác trong profile · 1109 workspace đang trong thùng rác · 400 validation (trống, >100 ký tự) · 1270/1271.
- `PATCH /api/v1/profiles/{profileId}/members/{userId}/role` `{role: "ADMIN" | "USER"}` ⇒ `data: null`. 1102 người gọi không phải
  Profile OWNER · 1122 đích không thuộc profile · **1343** đích là OWNER/CLIENT/chính mình hoặc role khác ADMIN/USER · **1344** xung
  đột đồng thời. **Không** đổi role trong workspace — màn workspace vẫn dùng route role của workspace.
- `POST /api/v1/profiles/{profileId}/ownership-transfer` `{targetUserId}` ⇒ `{profileId, newOwnerUserId, workspacesTransferred}`.
  1102 · 1122 · 1343 (đích là chính mình/OWNER/CLIENT) · 1344. Người gọi xuống ADMIN ngay, ở profile lẫn mọi workspace họ từng sở hữu
  (kể cả thùng rác) ⇒ FE tải lại roster/landing. JWT chỉ mang `UserRole`, role profile đọc DB mỗi request ⇒ không cần đăng nhập lại.
- Chuyển riêng MỘT workspace (không đổi chủ profile): `PATCH /api/v1/workspaces/{id}/members/{userId}/role` hai lượt — nâng người
  nhận lên `OWNER` (đòi Profile OWNER, không thì 1102), rồi tự hạ mình xuống `ADMIN` (ngược thứ tự ⇒ 1116 OWNER cuối cùng).
- E4 `DELETE /api/v1/profiles/{p}/cross-team-access/{userId}`: nay xoá luôn mọi lời mời vào workspace của profile đó + yêu cầu
  cross-team của người bị gỡ ⇒ danh sách lời mời/yêu cầu đổi theo. Có thể trả **1344** nếu đụng một lượt chuyển quyền cùng lúc.
- Mời/gỡ thành viên cấp profile dùng B1/B2 + E4 sẵn có; **N42:** ADMIN workspace mời role OWNER ⇒ 1102 (đòi Profile OWNER); ADMIN
  hạ/gỡ một OWNER ⇒ **1338** (trước 1116); E4 gỡ người là OWNER duy nhất của một workspace ⇒ **400/1116**, chuyển quyền trước;
  `invoice-preview` với id task ngoài workspace ⇒ **404/1125** (trước bỏ im).

## 5. Quản trị hệ thống + khoá tài khoản (AF E — N48 (2), AF-13/14)

- **Role `LOCKED` bị từ chối ở mọi cửa:** `POST /api/auth/login` ⇒ 401 **1003** (y hệt sai mật khẩu), `POST /api/auth/refresh` ⇒ 401
  **1005**, access token đang sống ⇒ 401 ở request kế tiếp, Google OAuth ⇒ redirect `…/auth/oauth2/callback?error=oauth2` không cookie.
- `POST /api/auth/impersonate` đích là ADMIN hệ thống ⇒ **403/1358** (đổi sau merge; xem đầu file). Đích đang khoá ⇒ 400/1251.
- Mới, chỉ `UserRole.ADMIN` (người khác ⇒ 403 `code: 403`, kể cả id bịa), BASE `/api/v1/admin/users`:
  - `GET ?q=&role=&page=1&size=20` ⇒ `PageResponse<AdminUserResponse>` (`items, currentPage, pageSize, totalElements, totalPages, hasNext,
    hasPrevious`). `q` khớp email/username/tên hiển thị không phân biệt hoa thường, quá 100 ký tự ⇒ 400; `size` kẹp 1..100.
    `AdminUserResponse` = `id, username, email, displayName, avatarUrl, role, roleBeforeLock, emailVerified, authProvider, lockedUntil,
    lastLoginAt, createdAt`.
  - `POST /{userId}/lock` ⇒ `AdminUserResponse`; người bị khoá văng khỏi mọi thiết bị ngay. **1345** đích là ADMIN (kể cả chính mình) ·
    1001 không có user · khoá lại tài khoản đã khoá ⇒ 200 không đổi.
  - `POST /{userId}/unlock` body tuỳ chọn `{role: "USER" | "CLIENT"}` ⇒ `AdminUserResponse`. Bỏ trống ⇒ trả role trước khi khoá; tài
    khoản khoá từ hệ cũ không có role đó ⇒ **1346** (FE hiện chọn USER/CLIENT rồi gửi lại) · role khác ⇒ 400 · chưa khoá ⇒ 200 không
    đổi. Phiên/token trước lúc khoá **không** sống lại — người dùng đăng nhập lại.
  - `POST /{userId}/password-reset` ⇒ `data: null`; gửi OTP tới email chính chủ (dùng tiếp màn quên mật khẩu). **1347** đích đang khoá
    hoặc không có email · 429 nếu email đó vừa xin OTP quá 5 lần/phút.
  - Ghi (lock/unlock/password-reset) trần 60/giờ mỗi admin ⇒ 429.
- Bỏ (code chết ở hệ cũ, không port): treasurer, tạo user tay.

## 6. Task hàng loạt + helper Velox (AF F — N48 (3))

- **Đổi hành vi endpoint cũ:** `PATCH /api/v1/tasks/{taskId}` từ chối khi `value`/`jobPriceUSD`/`wageVND`/`exchangeRate` **đổi thật** mà kỳ
  lương của workspace đã đóng: **400 1197** (đã chốt thưởng — cả kỳ) hoặc **400 1348** (assignee của task đã được trả lương kỳ này).
  Gửi lại đúng số cũ, hay chỉ sửa trường khác, vẫn 200. Workspace chưa có kỳ (`cycleMonth/cycleYear` null) không bị chặn. FE hiện
  message của lỗi, không nuốt thành "Lưu thất bại".
- Mới, BASE `/api/v1/workspaces/{workspaceId}/tasks/bulk`, Workspace ADMIN+. Body chung `items: [{taskId, version}]` (1–200, không trùng
  — sai ⇒ 400 `code: 400`). Response `data: {requested, succeeded, failed, results: [{taskId, ok, version, code, message}]}` đúng thứ tự
  gửi; `ok` ⇒ `version` mới; hỏng ⇒ `code` như endpoint lẻ (1125 cho task không thuộc workspace này). Lỗi cả request: 1103 không đủ
  quyền · 1270/1271 gói · 429 quá 30 lượt/phút mỗi user.
  - `POST /status` `{items, status, notes?}` — status sai ⇒ 400 1127 cả request. **Xoá hàng loạt = status `"Đã huỷ"`** (không có
    `bulk/delete`): task lưu trữ, hiện ở màn huỷ, khôi phục từng task bằng `POST /tasks/{id}/restore`. Đang thực hiện → Revision thiếu
    `productLink` ⇒ dòng 1136.
  - `POST /assign` `{items, assigneeId}` — `assigneeId: null` ⇒ thu hồi về chợ. Mỗi task một thông báo `TASK_ASSIGNED` (giao 50 task
    cho một người = 50 thông báo, thư theo preference/digest); dòng 1131/1132/1256 như giao lẻ.
  - `POST /update` `{items, deadline?, type?, value?, jobPriceUSD?, wageVND?, exchangeRate?, notesVi?, notesEn?, fileLink?,
    collectFilesLink?, links?: {linkRaw?, linkBroll?, submissionFolder?, referenceLink?, scriptLink?}}` — null = giữ nguyên (gửi `""`
    để làm trống); không có trường nào ⇒ 400; số âm ⇒ 400. **Không nhận `title`, `resources`, `references` nguyên khối:** link đi qua
    `links`, server ghép vào chuỗi đóng gói của TỪNG task (`RAW: … | BROLL: … | SUBMISSION: …`, `REF:… | SCRIPT:…`) và giữ các link khác.
    Dòng tiền thuộc kỳ đã đóng ⇒ 1197/1348, dòng khác vẫn ghi.
- Mới, Workspace ADMIN+ và gói có VELOX (1272), `data: null` = không có gì:
  - `GET /api/v1/workspaces/{ws}/clients/{clientId}/last-task-note` ⇒ `{note, sourceTaskId, sourceTitle, sourceWorkspaceId,
    sourceWorkspaceName, sourceClientName, sourceDate}` — ghi chú mới nhất (theo ngày TẠO task) của client đó trong các workspace của
    profile **mà bạn là thành viên**; client của profile khác ⇒ 400 1133.
  - `GET /api/v1/workspaces/{ws}/assignee-suggestion?deadline=2026-09-15T09:30:00` (tuỳ chọn) ⇒ `{userId, username, displayName,
    avatarUrl, openTaskCount}` — MEMBER ít task mở nhất mà việc giao sẽ được nhận (không bị khoá, không rank D, rảnh lúc
    `deadline`/bây giờ).

## 7. Bảng giá + mẫu giá (AF G — N48 (4))

- **Bảng giá** BASE `/api/v1/workspaces/{ws}/pricing-rules` (JWT nhân viên):
  - `GET` — MEMBER+. Trả `[{id, name, clientId, clientName, ruleType, config, isDefault, sortOrder, createdAt, updatedAt}]`, sắp default →
    `sortOrder` → cũ trước. **Non-admin nhận `config` đã lọc whitelist VND**: flat `{wageVND}` · per_minute `{wagePerMinuteVND,
    minimumVND?}` · tiered `{tiers:[{maxSeconds, wageVND, extraBlockSeconds?, extraWagePerBlock?}]}`; admin nhận đủ (`priceUSD`,
    `ratePerMinuteUSD`, `minimumUSD`, `tiers[].priceUSD/extraPerBlock`).
  - `POST` body `{name (1..100), clientId?, ruleType: "flat"|"per_minute"|"tiered_duration", config, isDefault?, sortOrder?}` — ADMIN+,
    workspace ACTIVE, gói có **VELOX** (1272), khoá ghi gói (1270/1271). `config` phải là object; khoá lạ, số âm, `maxSeconds` không
    nguyên/≤ 0/trùng, `tiers` rỗng, `custom` ⇒ **400 1350** với `message` chỉ tới khoá sai. `config` là chuỗi/số ⇒ 400 mã 400.
    `clientId` không thuộc profile hoặc không ACTIVE ⇒ 400 1133. `isDefault: true` = đặt mặc định ngay.
  - `PATCH /{id}` — MERGE theo khoá có mặt: `{name?, clientId? (null = về rule chung), ruleType?, config?, isDefault?, sortOrder?}`.
    **Đổi `ruleType` phải gửi kèm `config`** ⇒ không thì 1350. `{}` ⇒ 400. Id lạ/rule của workspace khác ⇒ **404 1349**.
  - `DELETE /{id}` — xoá cứng, 200 `data: null`; 1349. `POST /{id}/default` — chuyển cờ mặc định (một default mỗi workspace); hai lượt
    song song ⇒ bên thua **409 1351** — tải lại rồi thử lại.
  - `POST /quote` body `{ruleId?, clientId?, durationSeconds?}` — MEMBER+, gói có VELOX. `ruleId` vắng ⇒ server chọn như màn Velox cũ
    (rule của `clientId` hoặc rule chung, mặc định trước, rồi `sortOrder`); không rule ⇒ `data: null`. Trả `{ruleId, ruleName, ruleType,
    durationSeconds, priceUSD, wageVND}` — USD scale 2, VND nguyên; **non-admin không nhận `priceUSD`**. per_minute/tiered cần
    `durationSeconds > 0` ⇒ **400 1354** (FE hỏi nhập tay như hệ cũ); flat bỏ qua. **Hợp đồng `tasks/batch` không đổi:** FE gọi quote
    từng row rồi gửi `jobPriceUSD`/`wageVND` như hôm nay; engine FE có thể bỏ.
- **Mẫu giá** BASE `/api/v1/workspaces/{ws}/price-templates`: `GET` (MEMBER+; non-admin `priceUSD` null) · `POST {name (1..100),
  priceUSD?, wageVND?}` (ADMIN+, VELOX; cả hai vắng ⇒ 400; âm ⇒ 400; **hàng thứ 16 ⇒ 400 1353**; `sortOrder` = số hàng lúc tạo) ·
  `DELETE /{id}` (1352). Không có sửa (hệ cũ cũng không).
- Chung: mọi ghi ADMIN+ đều 429 khi > 60 lượt/phút; GRACE ⇒ đọc/quote vẫn chạy, ghi 1270; LOCKED ⇒ 1271 kể cả đọc. Audit
  `pricing_rule.created/updated/deleted/set_default`, `price_template.created/deleted` hiện ở bộ lọc P7.

## 8. Ngoài AF nhưng cùng nhánh — merge `feature/payroll-lock-impersonation-review-status` (2026-09-15)

Của chủ dự án, ghi ở đây để FE không dựng lệch:

- **Lương: khoá kỳ rồi mới trả.** `POST …/payroll/payments` (xác nhận) đòi kỳ **đã khoá** (chưa ⇒ **1355**) và `bonus` phải **đúng bằng**
  `MonthlyBonus` đã tính cho người đó (ngoài top-N ⇒ 0; lệch ⇒ **1356**) — client không tự chọn tiền thưởng. Hoàn thanh toán được cả khi
  khoá lẫn chưa. Tính lại thưởng / hoàn thưởng (mở khoá) khi kỳ còn thanh toán ⇒ **1357** — hoàn các thanh toán trước.
- `GET /api/v1/users/me/payroll` ⇒ `PayrollResponse[]` các khoản **đã chi** cho chính người gọi, mọi workspace, mới nhất trước.
- `GET /api/v1/users/me` khi đang đóng vai: thêm `impersonator: {id, username, displayName}` (null ở phiên thường) để UI hiện "đang xem
  với tư cách…" và nút quay lại. Phiên đóng vai nay **giữ qua refresh** (trước đây refresh đầu tiên biến nó thành phiên thường của
  người bị đóng vai); admin bị hạ role/xoá ⇒ refresh trả 401/1005.
- Roster yêu cầu cross-team chờ duyệt (E5): `ProfileAccessRequestResponse` thêm `username, displayName, avatarUrl` của người xin.
- Trang review: `TaskReviewAssetResponse` thêm `statusId` (chuỗi status Task, null = chưa đặt) + `rowVersion` để gửi lại làm
  `expectedRowVersion` ở `PUT …/status`.
- Portal khách: `PortalSnapshotResponse` thêm `acceptsRequests` (công tắc "Receive requests" của CRM) để tắt nút "New request" từ đầu
  thay vì lỗi lúc gửi.
