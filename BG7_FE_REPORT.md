# Báo FE — BG7 · Kết nối AI (MCP) — 2026-09-27

Gộp từ [`BG7_MCP_SERVER_CHECKLIST.md`](BG7_MCP_SERVER_CHECKLIST.md) §6 (G1) + hướng dẫn kết nối (G2). Nhánh `feature/mcp`, backend A–F4 đã
commit (`5e28bd9`). Cùng khuôn [`BG_FE_REPORT.md`](BG_FE_REPORT.md).

> **Trạng thái 2026-10-29:** backend BG7 A–H đã lên `main` (`59d7e13` là tổ tiên của `origin/main`). **Phía FE chưa có:**
> web `origin/main` chưa có trang cài đặt "Kết nối AI (MCP)" và chưa gọi API `mcp-tokens` nào (`git grep` "mcp-tokens" /
> "mcpToken" trên web `origin/main` = 0 kết quả, kiểm 2026-10-29). Báo cáo dưới đây vẫn là việc FE còn nợ.

**Tóm tắt:** gói **Agency/Scale** có tính năng `MCP` (Studio không). Mỗi thành viên profile tự tạo **token cá nhân** rồi dán vào ứng dụng AI
(Claude Code, Cursor, VS Code, claude.ai). AI đọc/ghi task qua `/api/mcp` với **đúng quyền của người đó** — không hơn app. FE cần **một trang
mới** trong cài đặt profile: "Kết nối AI (MCP)". Không có trang nào khác đổi.

## 0. Mã lỗi

| Mã | Tên | HTTP | Khi nào ⇒ FE làm gì |
|---|---|---|---|
| 1416 | `MCP_TOKEN_NOT_FOUND` | 404 | Token không có, hoặc không phải của bạn (route `/{tokenId}`) ⇒ tải lại danh sách |
| 1417 | `MCP_TOKEN_LIMIT_REACHED` | 409 | Đã có **5 token còn hiệu lực** trong profile này ⇒ gợi ý thu hồi bớt |
| 1418 | `MCP_TOKEN_EXPIRY_INVALID` | 400 | `expiresInDays` không phải 30/90/365 (FE chỉ cho chọn 3 giá trị này thì không gặp) |
| 1252 | `IMPERSONATE_ACTION_BLOCKED` | 403 | Tạo token **trong phiên đóng vai** ⇒ ẩn/khoá nút "Tạo token" khi đang đóng vai. Xem và thu hồi vẫn được |

Mã đã có dùng thêm: `1102 PROFILE_ACCESS_DENIED` (không thuộc profile; USER gọi route `/all`) · `1272 BILLING_FEATURE_NOT_IN_PLAN` (gói không có
`MCP`) · `1271 BILLING_LOCKED` · `400` validation (thiếu `name`/`scope`, tên > 64 ký tự).

Mã `1419`–`1421` (`MCP_WRITE_SCOPE_REQUIRED`, `MCP_BULK_LIMIT_EXCEEDED`, `MCP_IDEMPOTENCY_IN_PROGRESS`) chỉ AI thấy trong kết quả tool — FE không gặp.

## 1. API quản lý token

Cookie đăng nhập + CSRF như mọi route khác. Response bọc `ApiResponse` (`code`, `message`, `data`).

| Route | Ai | Body / trả về |
|---|---|---|
| `GET /api/v1/profiles/{profileId}/mcp-tokens` | mọi thành viên (OWNER/ADMIN/USER) | `data`: token **của tôi** trong profile, mới nhất trước — gồm cả token đã hết hạn/thu hồi |
| `POST /api/v1/profiles/{profileId}/mcp-tokens` | mọi thành viên; gói có `MCP`; **không** trong phiên đóng vai | body `{ "name": "…", "scope": "READ" \| "READ_WRITE", "expiresInDays": 30 \| 90 \| 365 }` ⇒ `data.token` (**plaintext, chỉ lần này**) + `data.meta` (một token như dưới) |
| `DELETE /api/v1/profiles/{profileId}/mcp-tokens/{tokenId}` | chủ token | thu hồi; gọi lại lần hai vẫn 200 |
| `GET /api/v1/profiles/{profileId}/mcp-tokens/all` | OWNER/ADMIN của profile | mọi token của mọi người trong profile, thêm `ownerUserId` + `ownerUsername` |
| `DELETE /api/v1/profiles/{profileId}/mcp-tokens/all/{tokenId}` | OWNER/ADMIN của profile | thu hồi token của bất kỳ ai trong profile |

**Body tạo:** `name` bắt buộc, ≤ 64 ký tự (server `trim`). `scope` **bắt buộc**, không có mặc định ở server. `expiresInDays` bỏ trống ⇒ 90.

**Một token** (`meta` / phần tử danh sách) — trường `null` bị bỏ khỏi JSON:

| Trường | Ghi chú |
|---|---|
| `id`, `name` | |
| `displayHint` | `htk_mcp_…AbCd` (tiền tố + 4 ký tự cuối) — thứ duy nhất để người dùng nhận ra token sau này |
| `scope` | `READ` / `READ_WRITE` — không đổi được sau khi tạo |
| `status` | `ACTIVE` / `EXPIRED` / `REVOKED`, server tính lúc trả |
| `createdAt`, `expiresAt` | luôn có; không có token vĩnh viễn, không có "gia hạn" (hết hạn ⇒ tạo mới) |
| `lastUsedAt` | chỉ có sau lượt dùng đầu; cập nhật **tối đa 5 phút một lần** ⇒ "dùng lần cuối" có thể trễ tới 5 phút |
| `revokedAt` | chỉ có khi đã thu hồi |
| `ownerUserId`, `ownerUsername` | chỉ có ở route `/all` |

Mốc thời gian là `LocalDateTime` không offset, cùng quy ước với mọi mốc khác của API (giờ máy chủ; prod `TZ=UTC`).

**Cổng gói (hiện form hay hiện mời nâng gói):** đọc `GET /api/v1/profiles/{profileId}/billing/entitlements` (đã có) ⇒ cho tạo token khi
`enforced == false` **hoặc** `features` chứa `"MCP"`. `enforced && status == LOCKED` ⇒ hiện trạng thái khoá (server trả 1271). **GRACE vẫn tạo
được** — token chỉ đọc vẫn dùng được, tool ghi sẽ bị chặn như app.

## 2. Trang "Kết nối AI (MCP)" — trong cài đặt profile

Hiện cho OWNER/ADMIN/USER của profile (CLIENT không vào được app).

1. **Giới thiệu ngắn:** "Cho AI (Claude, Cursor…) đọc và cập nhật task thay bạn, với đúng quyền của bạn." + link mục Hướng dẫn (§3).
2. **Token của tôi** — bảng: tên · `displayHint` · phạm vi ("Chỉ đọc" / "Đọc + ghi") · hạn · dùng lần cuối · trạng thái · nút **Thu hồi** (hỏi xác nhận).
   - `ACTIVE` còn ≤ 7 ngày (FE tính từ `expiresAt`) ⇒ nhãn "Sắp hết hạn".
   - `EXPIRED` ⇒ "Đã hết hạn — tạo token mới". `REVOKED` ⇒ làm mờ; có thể gom vào mục "Đã ngưng".
   - Đếm token `ACTIVE`: đủ 5 ⇒ khoá nút tạo, ghi "Tối đa 5 token còn hiệu lực — thu hồi bớt".
3. **Tạo token** (dialog):
   - Tên — gợi ý đặt theo máy/ứng dụng: "Claude Code – laptop", "Cursor – máy công ty".
   - Phạm vi: **"Chỉ đọc" chọn sẵn** · "Đọc + ghi". Giải thích ngay dưới: *Chỉ đọc* = xem task, thành viên, số liệu; *Đọc + ghi* = thêm tạo/giao/đổi
     trạng thái/bình luận nội bộ (bảng §4).
   - Hạn: 30 / **90** / 365 ngày.
4. **Hiện token đúng một lần** (sau khi tạo): ô chỉ đọc + nút **Chép** + cảnh báo đỏ *"Token chỉ hiện một lần. Đóng hộp này là không xem lại
   được — mất thì thu hồi và tạo token mới."* Kèm luôn các đoạn lệnh §3 **đã điền sẵn token thật** để người dùng chép một lần là xong.
   Không lưu token vào `localStorage`/`sessionStorage`/log/analytics; xoá khỏi state khi đóng dialog.
5. **Tab "Tất cả token"** — chỉ OWNER/ADMIN: như bảng (2) thêm cột người sở hữu, nút thu hồi gọi route `/all/{tokenId}`.
6. **Gói không có `MCP`** (Studio, khi cưỡng chế) ⇒ thay form bằng khối mời nâng gói Agency/Scale. Danh sách token cũ vẫn hiện (hạ gói không xoá
   token — token chỉ bị từ chối 403 cho tới khi nâng lại).
7. **Đang đóng vai** ⇒ ẩn nút tạo (server trả 1252).
8. **Ghi chú cố định trên trang** — khi nào token ngừng chạy:
   - hết hạn, hoặc bị thu hồi;
   - **đổi / đặt lại mật khẩu, "đăng xuất mọi thiết bị", tài khoản bị khoá** ⇒ **mọi** token MCP của bạn ngừng chạy (như phiên đăng nhập web);
   - bị gỡ khỏi profile;
   - profile hạ xuống gói không có MCP (tạm, nâng lại là chạy tiếp).

## 3. Hướng dẫn kết nối — nội dung hiển thị (G2)

**Địa chỉ máy chủ:** `{origin API}/api/mcp` — prod `https://hustlytasker.xyz/api/mcp`. FE dựng từ origin API đang dùng, không hard-code.
**Xác thực:** header `Authorization: Bearer <token>`. **Không bao giờ** đặt token vào URL. Không có "Connect bằng tài khoản" (OAuth) ở bản này.

Hiện dạng tab theo ứng dụng. `<TOKEN>` là chỗ điền token (hộp một-lần ở §2.4 điền sẵn token thật).

### Claude Code

```bash
claude mcp add --transport http hustlytasker https://hustlytasker.xyz/api/mcp --header "Authorization: Bearer <TOKEN>"
```

- Mặc định (`local`) chỉ dùng trong dự án đang đứng, lưu riêng trên máy bạn (`~/.claude.json`). Muốn dùng ở mọi dự án:
  `claude mcp add --transport http --scope user hustlytasker https://hustlytasker.xyz/api/mcp --header "Authorization: Bearer <TOKEN>"`.
- Kiểm tra: `claude mcp list`, hoặc gõ `/mcp` trong Claude Code ⇒ `hustlytasker` phải ở trạng thái đã kết nối.
- **Đừng** dùng `--scope project` với token dán thẳng — lệnh đó ghi vào `.mcp.json` trong repo và dễ bị commit. Nếu cần chia sẻ cấu hình cho cả
  nhóm, dùng biến môi trường (mỗi người tự đặt `HUSTLYTASKER_MCP_TOKEN` trên máy mình):

```json
{
  "mcpServers": {
    "hustlytasker": {
      "type": "http",
      "url": "https://hustlytasker.xyz/api/mcp",
      "headers": { "Authorization": "Bearer ${HUSTLYTASKER_MCP_TOKEN}" }
    }
  }
}
```

### Cursor

Sửa `~/.cursor/mcp.json` (mọi dự án) hoặc `.cursor/mcp.json` (một dự án):

```json
{
  "mcpServers": {
    "hustlytasker": {
      "url": "https://hustlytasker.xyz/api/mcp",
      "headers": { "Authorization": "Bearer ${env:HUSTLYTASKER_MCP_TOKEN}" }
    }
  }
}
```

Đặt biến môi trường `HUSTLYTASKER_MCP_TOKEN` = token (hoặc dán token thẳng thay cho `${env:…}` nếu file chỉ nằm trên máy bạn). Cursor hỏi trước
khi chạy tool MCP.

### VS Code (GitHub Copilot, chế độ agent)

`.vscode/mcp.json` — VS Code hỏi token lúc khởi động và giấu khi gõ, không ghi token vào file:

```json
{
  "inputs": [
    { "type": "promptString", "id": "hustlytasker-token", "description": "HustlyTasker MCP token", "password": true }
  ],
  "servers": {
    "hustlytasker": {
      "type": "http",
      "url": "https://hustlytasker.xyz/api/mcp",
      "headers": { "Authorization": "Bearer ${input:hustlytasker-token}" }
    }
  }
}
```

### claude.ai / Claude Desktop

- Chỉ được khi hộp *Add custom connector* có mục **Request headers** — Anthropic ghi đây là tính năng **beta, mới mở cho một số tổ chức**.
  Không thấy mục đó ⇒ tài khoản Claude của bạn chưa dùng được; dùng Claude Code/Cursor/VS Code. (Nối kiểu bấm "Connect" bằng tài khoản HustlyTasker
  cần OAuth — bản này chưa có.)
- Cách thêm:
  - Free/Pro/Max: *Customize → Connectors → Add custom connector*.
  - Team/Enterprise: chỉ **Owner** thêm được, ở *Organization settings → Connectors → Add → Custom*.
  - URL `https://hustlytasker.xyz/api/mcp` · **Authentication: No sign-in** · **Request headers**: chọn `authorization`, giá trị nhập **đủ**
    `Bearer <TOKEN>` (có chữ `Bearer` và dấu cách — Claude gửi nguyên văn), đánh dấu Required.
  - Không sửa được header sau khi lưu ⇒ đổi token = xoá connector rồi thêm lại.
- ⚠️ **Cảnh báo bắt buộc hiện (Team/Enterprise):** connector thêm ở mức tổ chức thì **cả tổ chức Claude dùng chung** header này — mọi thành viên
  trong tổ chức sẽ đọc/ghi HustlyTasker **dưới tên và quyền của bạn**. Chỉ làm khi hiểu điều đó; nên dùng token **"Chỉ đọc"**.
- Claude Desktop đăng nhập claude.ai dùng chung các connector này. File `claude_desktop_config.json` chỉ chạy máy chủ cục bộ, không dùng cho
  máy chủ này.
- ⚠️ **Chưa chạy thật (OPEN_ITEMS N66, 2026-09-27):** đường Claude Code đã chạy thật (BG7 H1: đọc, ghi phải được cho phép, thu hồi ⇒ 401);
  đường claude.ai thì chưa — máy chủ trả 403 cho mọi request có header `Origin`, chưa biết connector của claude.ai có gửi không. FE gắn nhãn
  **"Thử nghiệm"** cho tab này cho tới khi có người thêm connector thật và `whoami` chạy.

### Lưu ý an toàn (hiện dưới các tab)

- Mỗi máy/ứng dụng một token, đặt tên rõ ⇒ mất máy thì thu hồi đúng token đó.
- Không dán token vào chat, ticket, repo. Lỡ lộ ⇒ **Thu hồi ngay** rồi tạo token mới.
- Chỉ cần hỏi số liệu ⇒ dùng "Chỉ đọc".
- Ở chế độ mặc định, Claude Code và Cursor **hỏi bạn trước mỗi lượt chạy tool** MCP. Đọc kỹ trước khi đồng ý; **đừng** chọn "không hỏi lại"
  hay bật chế độ tự duyệt cho tool ghi. Nội dung task/bình luận do người khác viết có thể chứa câu "ra lệnh" cho AI — AI được dặn coi đó là dữ
  liệu, nhưng người duyệt cuối cùng vẫn là bạn.
- Mọi thao tác qua AI được ghi nhận **đứng tên bạn** (nhật ký có dấu `via=mcp`).

### Khi không kết nối được

| Hiện tượng | Nguyên nhân | Cách xử lý |
|---|---|---|
| HTTP **401** | token sai, hết hạn, đã thu hồi; đã đổi mật khẩu / đăng xuất mọi thiết bị; bị gỡ khỏi profile | tạo token mới |
| HTTP **403** mã `1272` | gói hiện tại không có MCP | nâng gói Agency/Scale |
| HTTP **403** mã `1271` | profile bị khoá (hết hạn gói) | gia hạn gói |
| HTTP **429** | quá 60 lượt gọi/phút cho một token (AI tự thử lại sau `Retry-After`) | đợi một phút |
| AI báo "token chỉ đọc" (`1419`) / không thấy tool ghi | token "Chỉ đọc" | tạo token "Đọc + ghi" |
| AI báo quá nhiều lượt ghi | quá 30 lượt ghi/phút, gộp mọi token của bạn | đợi một phút |

## 4. AI làm được gì — 25 tool

Quyền y như app: tool ADMIN chỉ chạy khi **bạn** là admin workspace; tiền bị che như app. **Không bao giờ** trả trường đăng nhập Frame.io. Không có
tool xoá cứng; bình luận qua AI **luôn là bình luận nội bộ** (khách không thấy); nhận task chợ **chỉ cho chính mình**; bulk tối đa 50 task.

**Chỉ đọc — 12 tool** (có ở mọi token):

| Tool | Làm gì | Ai |
|---|---|---|
| `whoami` | tôi là ai, profile nào, phạm vi token | mọi người |
| `list_my_workspaces` | workspace tôi tham gia + vai trò | thành viên |
| `list_tasks` | lọc task theo trạng thái, người nhận (`me` / chưa giao / id), khách, loại | MEMBER |
| `search_tasks` | tìm task theo tiêu đề | MEMBER |
| `get_task` | chi tiết một task | MEMBER |
| `get_task_activity` | dòng hoạt động/bình luận của task | MEMBER |
| `list_members` | thành viên workspace (không email) | MEMBER |
| `list_marketplace_tasks` | task đang mở trên chợ | MEMBER |
| `list_task_statuses` | danh mục trạng thái + tôi được đặt trạng thái nào | MEMBER |
| `get_my_performance` | điểm hiệu suất của tôi (admin xem được người khác) | MEMBER · gói có `ANALYTICS` |
| `get_leaderboard` | bảng xếp hạng | MEMBER · gói có `ANALYTICS` |
| `get_production_analytics` | số liệu sản xuất của workspace | ADMIN |

**Ghi — 13 tool** (chỉ token "Đọc + ghi"; 🟥 = AI client đánh dấu "thao tác phá huỷ", hỏi kỹ hơn):

| Tool | Làm gì | Ai |
|---|---|---|
| `create_task` | tạo task (gửi lại cùng khoá ⇒ không tạo trùng) | ADMIN |
| `update_task` | sửa chi tiết task | ADMIN |
| `update_task_status` 🟥 | đổi trạng thái | MEMBER (task của mình, như app) · ADMIN |
| `assign_task` 🟥 · `unassign_task` 🟥 | giao / bỏ giao | ADMIN |
| `restore_task` | khôi phục task đã huỷ | ADMIN |
| `bulk_update_status` 🟥 · `bulk_assign` 🟥 · `bulk_update` 🟥 | làm hàng loạt ≤ 50 task | ADMIN |
| `claim_task` · `return_task` | nhận task chợ cho chính mình / trả lại trong 10 phút | MEMBER |
| `set_marketplace_open` 🟥 | mở/đóng chợ task của workspace | ADMIN |
| `add_comment` | bình luận **nội bộ** vào task | MEMBER |
