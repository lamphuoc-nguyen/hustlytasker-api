# Chuẩn bị go-live — VPS mới, sao lưu, staging, chuyển DB và cắt Neon

> Viết 2026-10-13. Đọc cùng: [`NEON_DATA_MIGRATION_RUNBOOK.md`](../NEON_DATA_MIGRATION_RUNBOOK.md) (quy trình chuyển dữ liệu,
> §0.1 kết quả hai lần tập) và plan [`docs/plans/2026-10-12-gitnexus-plan-preprod-review-staging-test.md`](../docs/plans/2026-10-12-gitnexus-plan-preprod-review-staging-test.md).
> ⚠️ File `.md`, `.sh`, `.ps1` bị `.gitignore` bỏ qua — tài liệu này và script trong `deploy/backup/` chỉ nằm trên máy này
> cho tới khi thêm dòng phủ định (§1.3).

> **Đính chính 2026-10-29 (kiểm bằng git / VPS / code — đọc trước mọi mục bên dưới):**
> - **Cutover dời khỏi 31/10** (chủ dự án 2026-10-29: không làm tuần này, **chưa có ngày mới**; giữ sync hằng tuần). Mọi ngày
>   trong lịch §0.3 và tiêu đề §8/§9 ("Tuần 23–29/10", "Ngày 30/10", "Đêm cutover (31/10)", `neon-final-20261031`, "~14/11")
>   là **ngày cũ; cutover dời, chưa có ngày mới** — giữ nguyên làm lịch sử, thay ngày khi chốt.
> - Cảnh báo cron 🔴 §6b / §9 bước 1b **vẫn áp dụng cho BẤT KỲ cutover nào rơi vào thứ Bảy** (cron `0 19 * * 6`); ngày khác
>   thì vẫn gỡ cron trước đóng băng như cũ.
> - **Mô hình nhánh đã đổi:** nhánh làm việc → PR → `main`; merge vào `main` là CD tự deploy (§6c, sống từ 2026-10-14). Mô hình
>   "`dev` = pre-prod, tag `rc`/`v1.0.0`" (§0.1 dòng Nhánh, §1.2, §1.4, §5, §8.1) **đã bỏ**; `origin/dev` đứng yên ở `24372e6`
>   (2026-10-13). Tag duy nhất: `rc-2026-10-a`.
> - **Staging đang TẮT** (volume giữ nguyên). Review Mux + R2 thật chạy trên `.com` từ 2026-10-13.
> - **R2 bị Cloudflare chặn** (403 NotEntitled "Please enable R2") ⇒ backup DB đêm 26/10, 27/10, 28/10 **thất bại** — xem
>   `OPEN_ITEMS.md` **N77**. §9 bước 4 (lưu bản lưu trữ cuối của Neon lên R2) và §4.5 / §8.2 restore thử **phụ thuộc** việc bật
>   lại R2.

## 0. Tổng quan

### 0.1 Quyết định đã chốt (chủ dự án, 2026-10-12)

| Chủ đề | Quyết định |
|---|---|
| Ngày cutover | **Tối 31/10/2026**, lúc sang tháng 11 |
| Chuẩn dữ liệu | **Spring là chuẩn** — 9 bảng hệ cũ không mang sang (runbook §0.1) |
| Máy chủ | **VPS mới 2 vCPU / 4 GB** (DigitalOcean): làm staging trước, thành production sau cutover. VPS cũ (1 vCPU / 2 GB, đang chạy hệ cũ) **không đụng tới** — làm đường lùi, xoá sau ~2 tuần |
| DB | Postgres tự host trên VPS mới. **Cắt Neon** sau khi hệ mới ổn định |
| Sao lưu | Mỗi đêm `pg_dump` mã hoá `age` → **Cloudflare R2** (bản chính, 90 ngày) · **DigitalOcean Backups** hàng tuần (cả máy) · máy Windows tự kéo về khi bật (bản phụ; sau này mini PC) |
| Mini PC | Chỉ để chứa bản sao lưu + host portfolio — không host production |
| **Domain (2026-10-13)** | Hệ mới chạy trên **`hustlytasker.com`** (Mắt Bão, NS `ns1/ns2.matbao.com`) — **không** phải `.xyz`. Mọi `hustlytasker.xyz` trong tài liệu này đọc là `.com`. `.xyz` (DNS ở tài khoản Vercel **đang bị suspend**) chỉ còn để redirect sang `.com` nếu sửa được DNS. Phải đăng ký lại cho `.com`: Paddle live (duyệt domain — vài ngày), Google OAuth, Resend, webhook Mux/Paddle, CORS R2 |
| Staging | `staging.hustlytasker.com` (~~đang chạy từ 13/10~~ **Đính chính 2026-10-29: đang TẮT**, volume giữ nguyên — §6b), khoá mật khẩu, mọi kênh gửi ra ngoài tắt |
| D1 | Link thông báo: redirect ở web (đã làm, `FE/next.config.ts`) |
| D2 | Image web: `FE/Dockerfile` (đã làm, đã build thử) |
| Nhánh (2026-10-13) | **`dev` = pre-prod** (staging chạy image build từ `dev`), **`main` = production** (image prod build từ tag trên `main`). Luồng: `feature/*` → PR → `dev` → PR → `main`. Đợt này: `review-v2` → `dev` → `main` (§1.4). **Đính chính 2026-10-29:** mô hình này đã bỏ — nay nhánh làm việc → PR → `main` + CD tự deploy (§6c); `origin/dev` đứng yên ở `24372e6` |

### 0.2 Chi phí

| | Hiện tại | Sau cutover |
|---|---|---|
| VPS | ~12 USD (2 GB) | ~24 USD (4 GB) |
| DigitalOcean Backups | — | ~4,8 USD (20% giá máy) |
| Neon | 20–25 USD | 0 |
| R2 sao lưu | — | 0 (trong 10 GB miễn phí) |
| **Tổng / tháng** | **~32–37 USD** | **~29 USD** |

Chạy song song hai VPS từ nay tới ~14/11: thêm ~15–20 USD một lần.

### 0.3 Lịch

| Ngày | Việc | Mục |
|---|---|---|
| 13/10 | Commit + PR + đóng băng `dev` · tạo VPS · dựng máy · dựng sao lưu | §1–§4 |
| 14/10 | Build + push image RC · DNS staging · staging lên · **tập lần 3 trên VPS** | §5–§7 |
| 15–22/10 | Review code (plan Phase 2) · E2E theo vai trò (plan §8.3) · sửa lỗi → RC mới | plan |
| 23–24/10 | Diễn tập rollback · ~~hạ TTL DNS `hustlytasker.xyz`~~ **bỏ: không vào được DNS .xyz** | §8 |
| 27–29/10 | Tập lần cuối (dữ liệu mới nhất) · email báo bảo trì · go/no-go | §8 |
| 30/10 | Xoá hàng `global-system-settings` trên Neon prod · chốt lương tháng 10 ở hệ cũ | §8.2 |
| **31/10 tối** | **Cutover** | §9 |
| ~14/11 | Xoá VPS cũ · lưu trữ dump cuối · dừng Neon | §10 |

### 0.4 Ba luật an toàn

1. **Staging không bao giờ cầm khoá production** (R2, Mux, Paddle live, Resend). Khoá prod trên staging ⇒ janitor dọn rác của
   staging xoá được video thật của khách.
2. **Không chạy staging và production cùng lúc trên VPS mới** — mỗi bộ ~3 GB RAM, cùng chiếm cổng 80/443.
3. **Không bao giờ ghi lên Neon prod** cho tới bước xoá hàng G7 (§8.2) và lúc đóng băng (§9). Mọi lần tập dùng branch.

---

## 1. Trước khi tạo VPS (máy này)

### 1.1 Commit các thay đổi đang chờ

**hustlytasker-web** (`review-v1`):

| File | Nội dung |
|---|---|
| `FE/next.config.ts` | Redirect `/hq/*`, `/projects/*`, `/discussions` → `/dashboard/...` (D1) · `output: "standalone"` |
| `FE/Dockerfile`, `FE/.dockerignore` (mới) | Image web: Next standalone, port 80, user `node` (D2) |
| `FE/package-lock.json` | Thêm 8 mục gói tuỳ chọn Linux bị npm trên Windows lược mất (`@emnapi/runtime`…) — thiếu thì `npm ci` trong Docker/VPS lỗi. 0 phiên bản đổi |

Gợi ý commit: `build(web): Dockerfile + standalone output, notification-link redirects, Linux-complete lockfile`

**hustlytasker-api** (`review-v1`):

| File | Nội dung |
|---|---|
| `Caddyfile` | HSTS 1 năm + CSP Report-Only cho mọi response (C4) |
| `docker-compose.yml` | Service `web`: bỏ `env_file: .env` (web không cần bí mật của API), sửa mô tả |
| `deploy/staging/docker-compose.staging.yml`, `Caddyfile.staging`, `env.staging.example` (mới) | Stack staging (C5) |
| `deploy/backup/backup.env.example` (mới) | Cấu hình mẫu sao lưu |

Gợi ý commit: `ops: staging stack, Caddy security headers, nightly encrypted backup config`

Đã kiểm: web lint + 605/605 test, image web build + chạy (bundle không có `localhost:8080`, redirect đúng, giữ query);
`caddy validate` cả hai Caddyfile; `docker compose config` của staging; `backup.sh` chạy thật + giải mã + restore 2000/2000 dòng.

### 1.2 PR, CI, đóng băng

1. **Trước khi mở PR**, nâng timeout CI: `.github/workflows/ci.yml` job `Build & test` `timeout-minutes: 150` → `200`
   (lần gần nhất 116 phút; `review-v1` thêm 83 class test; local 2 h 37). Thêm `-DknownExploitedEnabled=false` vào lệnh OWASP
   (CISA trả 403).
   > **Đính chính 2026-10-29:** nâng 150 → 200 không còn cần — N68 (tăng tốc CI) đã lên `main` (`358d4a5`), trọn bộ test
   > ~9 phút; `ci.yml` một job `Build & test` ở `209db0f`.
2. PR `review-v1` → `dev` ở **cả hai repo**, merge khi CI xanh. `dev` khi đó có thêm `018fd79` (link thông báo không
   `/dashboard`) — chính vì vậy cần redirect của web.
3. **Đóng băng `dev`**: tới cutover chỉ merge bản sửa lỗi tìm ra khi review/test.
4. Tag RC trên commit `dev`: `rc-2026-10-a` (cả hai repo).

### 1.3 Cho script ops vào git (khuyên)

Luật trong `.gitignore` (dòng 98): *"Script THẬT SỰ cần commit thì thêm một dòng phủ định đích danh"*. Thêm cuối khối `*.sh`:

```gitignore
!deploy/**/*.sh
!deploy/**/*.ps1
!deploy/**/*.md
```

Không thêm thì `deploy/backup/*.sh|*.ps1` và tài liệu này chỉ sống trên máy này — mất máy là mất.

### 1.4 Mô hình nhánh: `dev` = pre-prod, `main` = production

> **Đính chính 2026-10-29:** mục này là lịch sử. Mô hình đang dùng: nhánh làm việc → PR → `main`, merge là CD tự deploy
> (§6c). `origin/dev` đứng yên ở `24372e6` (2026-10-13); không còn PR `dev` → `main`, không tag `v1.0.0`.

**Vì sao phải sửa `main` trước (repo API):** `main` chỉ có `70c5033` "Initial commit" (03/08, một file `.gitignore`) còn
`dev` mọc từ gốc riêng `07f9b43` (05/08) — hai lịch sử **không có tổ tiên chung**, GitHub không tạo được PR `dev` → `main`.
Repo **web** không gặp chuyện này (`main` và `dev` chung lịch sử) — bỏ qua bước 2–3 cho web.

1. PR `review-v2` → `dev`, đợi `Build & test` xanh (~10–15 phút), merge.
2. **Nối `main` vào lịch sử `dev`** (chỉ một lần — `main` không có gì cần giữ):
   GitHub → Settings → Branches → luật của `main` → tạm bật *Allow force pushes* → chạy
   ```bash
   git fetch origin && git push origin origin/dev:refs/heads/main --force
   ```
   → tắt lại *Allow force pushes*. Từ đây `main` = `dev`, mọi PR `dev` → `main` sau này là PR thường.
3. Luật bảo vệ (Settings → Branches):

   | | `dev` | `main` |
   |---|---|---|
   | Require PR | có | có |
   | Required check | `Build & test` (đã có) | `Build & test` (đã có) |
   | Require up to date (strict) | có (đã có) | có (đã có) |
   | Required approvals | 0 | **0** (đang là 1 — làm một mình thì không tự approve được PR của mình) |
   | Allow force pushes / deletions | tắt | tắt |

   Web: thêm luật *Require PR* cho `main` (web chưa có CI nên chưa có check bắt buộc — chạy tay §1.1).
4. **Phát hành lên production** (đêm cutover hoặc mỗi lần sau): PR `dev` → `main` (CI chạy lại trên PR) → merge →
   tag trên `main` (`v1.0.0`) → build image prod từ tag đó (§5). Staging luôn chạy image build từ `dev`.
5. **Sửa gấp production:** nhánh `hotfix/*` tách từ `main` → PR → `main` → rồi PR `main` → `dev` để `dev` không mất bản sửa.

Cache OWASP được lưu khi push lên `dev` **và** `main` (`ci.yml`): một PR chỉ đọc được cache của nhánh đích và nhánh mặc
định (`main`), nên PR `dev` → `main` cần cache của `main`, không thấy cache của `dev`.

### 1.5 Xoay khoá NVD

Khoá NVD đã hiện trong lịch sử Terminal 1 (2026-10-12). Tạo khoá mới ở nvd.nist.gov, xoá lịch sử PowerShell
(`Clear-History` + file `(Get-PSReadLineOption).HistorySavePath`). Lần sau: `Read-Host -AsSecureString`.

---

## 2. Tạo VPS mới (DigitalOcean)

| Mục | Chọn |
|---|---|
| Image | Ubuntu 24.04 LTS x64 |
| Gói | Basic · Regular · **2 vCPU / 4 GB / 80 GB** |
| Vùng | **Singapore (SGP1)** — gần người dùng VN; DB nằm trên máy nên không còn phụ thuộc Neon ở Mỹ |
| Xác thực | **SSH key** (không dùng mật khẩu) |
| Backups | **Bật — Weekly** |
| Tên | `hustlytasker-prod-1` |
| Cloud Firewall | Inbound: 22 (chỉ IP của bạn nếu cố định), 80, 443 TCP, 443 UDP. Outbound: tất cả |

Ghi lại IP mới: `<NEW_IP>`.

---

## 3. Dựng máy lần đầu

SSH vào bằng root: `ssh root@<NEW_IP>`.

### 3.1 Cập nhật, giờ hệ thống, user riêng

```bash
apt update && apt -y full-upgrade && apt -y install ufw fail2ban unattended-upgrades curl ca-certificates gnupg postgresql-client age rclone
timedatectl set-timezone UTC
adduser --disabled-password --gecos "" deploy
usermod -aG sudo deploy
mkdir -p /home/deploy/.ssh && cp /root/.ssh/authorized_keys /home/deploy/.ssh/ && chown -R deploy:deploy /home/deploy/.ssh && chmod 700 /home/deploy/.ssh
```

Đặt mật khẩu sudo cho `deploy` (`passwd deploy`), mở **cửa sổ SSH thứ hai** bằng `deploy` để chắc vào được, rồi mới khoá root:

```bash
sed -i 's/^#\?PermitRootLogin .*/PermitRootLogin no/; s/^#\?PasswordAuthentication .*/PasswordAuthentication no/' /etc/ssh/sshd_config
systemctl restart ssh
```

### 3.2 Tường lửa + fail2ban

```bash
ufw default deny incoming && ufw default allow outgoing
ufw allow OpenSSH && ufw allow 80/tcp && ufw allow 443/tcp && ufw allow 443/udp
ufw --force enable && systemctl enable --now fail2ban
```

⚠️ Docker mở cổng bằng iptables riêng, vượt qua ufw. Compose của repo chỉ publish 80/443 (Caddy) — **đừng thêm `ports:` cho
db/redis/api**.

### 3.3 Swap 2 GB

```bash
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
sysctl vm.swappiness=10 && echo 'vm.swappiness=10' > /etc/sysctl.d/99-swappiness.conf
```

### 3.4 Docker (kho apt chính thức)

```bash
install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo $VERSION_CODENAME) stable" > /etc/apt/sources.list.d/docker.list
apt update && apt -y install docker-ce docker-ce-cli containerd.io docker-compose-plugin
usermod -aG docker deploy
docker --version && docker compose version
```

Log container không phình đầy đĩa — `/etc/docker/daemon.json`:

```json
{ "log-driver": "json-file", "log-opts": { "max-size": "20m", "max-file": "5" } }
```

rồi `systemctl restart docker`.

### 3.5 Thư mục và file của stack

```bash
mkdir -p /opt/hustlytasker/deploy/staging /opt/hustlytasker/deploy/backup /etc/hustlytasker /var/backups/hustlytasker
chown -R deploy:deploy /opt/hustlytasker
```

Từ **máy Windows này** (PowerShell, trong `E:\Work\HustlyTasker\hustlytasker-api`):

```powershell
scp docker-compose.yml Caddyfile deploy@<NEW_IP>:/opt/hustlytasker/
scp deploy/staging/docker-compose.staging.yml deploy/staging/Caddyfile.staging deploy/staging/env.staging.example deploy@<NEW_IP>:/opt/hustlytasker/deploy/staging/
scp deploy/backup/backup.sh deploy/backup/backup.env.example deploy@<NEW_IP>:/opt/hustlytasker/deploy/backup/
```

Trên VPS: `chmod +x /opt/hustlytasker/deploy/backup/backup.sh` (file `.sh` từ Windows: chạy `sed -i 's/\r$//'` nếu báo
`bad interpreter`).

---

## 4. Sao lưu

### 4.1 Khoá mã hoá `age` (máy Windows — làm MỘT lần)

```powershell
winget install FiloSottile.age
age-keygen -o "$env:USERPROFILE\hustly-backup-age-key.txt"
```

- Dòng `# public key: age1...` → điền `AGE_RECIPIENT` trên VPS (§4.3).
- **File khoá bí mật** là thứ duy nhất mở được bản sao lưu: chép vào trình quản lý mật khẩu **và** một USB, rồi xoá khỏi ổ
  máy nếu muốn. **Mất khoá = mất mọi bản sao lưu.** Không bao giờ đưa nó lên VPS, R2 hay mini PC.

### 4.2 R2: bucket + 2 token

Cloudflare dashboard → R2:
1. Tạo bucket **`hustly-db-backups`** → Settings → **Object lifecycle**: xoá object sau **90 ngày**.
2. API token **cho VPS**: *Object Read & Write*, chỉ bucket `hustly-db-backups`. (Không dùng lại token của `hustly-review` /
   `hustly-public`.)
3. API token **cho máy Windows / mini PC**: *Object Read only*, chỉ bucket `hustly-db-backups`.

### 4.3 Trên VPS: rclone + cấu hình + cron

⚠️ `rclone` của apt Ubuntu 24.04 là **1.60 (2022) — R2 trả `501 NotImplemented`** cho mọi lệnh upload (gặp 2026-10-13).
Cài bản chính thức trước (đã làm trên `hustlytasker-prod-1`, v1.75.2; apt không hạ cấp nhưng cũng không tự nâng):

```bash
V=$(curl -fsS https://downloads.rclone.org/version.txt | awk '{print $2}')
curl -fsSO "https://downloads.rclone.org/$V/rclone-$V-linux-amd64.deb" && curl -fsSO "https://downloads.rclone.org/$V/SHA256SUMS"
sha256sum --check --ignore-missing SHA256SUMS && sudo dpkg -i "rclone-$V-linux-amd64.deb"
```

Khoá R2 nhập qua prompt (không lưu lịch sử). Kiểm độ dài: Access Key ID **32**, Secret **64** (128 = dán hai lần; "Token
value" của Cloudflare **không** phải khoá S3):

```bash
read -rp "Access Key ID: " K; read -rsp "Secret Access Key: " S; echo
sudo rclone config create r2-backup s3 provider=Cloudflare access_key_id="$K" secret_access_key="$S" region=auto endpoint=https://<ACCOUNT_ID>.r2.cloudflarestorage.com no_check_bucket=true; unset K S
sudo cp /opt/hustlytasker/deploy/backup/backup.env.example /etc/hustlytasker/backup.env
sudo chmod 600 /etc/hustlytasker/backup.env && sudo nano /etc/hustlytasker/backup.env
```

Healthchecks.io (miễn phí): tạo check *period 1 day, grace 1 hour*, gắn kênh Telegram/email → dán URL vào `HC_URL`.

Chạy tay một lần (sau khi staging đã lên, §6 — cần container `db`): `sudo /opt/hustlytasker/deploy/backup/backup.sh`
→ phải in `backup ok: hustlytasker-<ngày>.dump.age`, file xuất hiện trong R2, Healthchecks chuyển xanh. Rồi đặt cron:

```bash
echo '30 19 * * * root /opt/hustlytasker/deploy/backup/backup.sh >> /var/log/hustlytasker-backup.log 2>&1' | sudo tee /etc/cron.d/hustlytasker-backup
```

19:30 UTC = 02:30 giờ VN. Script: `pg_dump -Fc` trong container → mã hoá `age` ngay trên luồng (không có bản rõ trên đĩa) →
giữ 7 bản trên VPS → đẩy R2 → ping Healthchecks; lỗi ở đâu cũng ping `/fail`.

### 4.4 Máy Windows: tự kéo bản sao lưu về

```powershell
winget install Rclone.Rclone
rclone config create hustly-backup-ro s3 provider=Cloudflare access_key_id=<RO_KEY_ID> secret_access_key=<RO_SECRET> endpoint=https://<ACCOUNT_ID>.r2.cloudflarestorage.com
powershell -NoProfile -ExecutionPolicy Bypass -File E:\Work\HustlyTasker\hustlytasker-api\deploy\backup\register-pull-task.ps1 -At 20:00
Start-ScheduledTask -TaskName "HustlyTasker DB backup pull"
```

- Chạy 20:00 hằng ngày; máy tắt lúc đó thì **tự chạy bù khi bật lại** (`StartWhenAvailable`).
- Lưu ở `%USERPROFILE%\Backups\HustlyTasker`, giữ 30 bản; nhật ký `pull-backup.log` (dòng `WARNING` nếu bản mới nhất > 36 giờ).
- File vẫn **đang mã hoá** — máy này không cần khoá bí mật để kéo về.
- Mini PC sau này: cùng token chỉ-đọc; Linux thì `rclone copy hustly-backup-ro:hustly-db-backups/daily <thư mục> --max-age 14d`
  trong cron. Portfolio trên mini PC chạy container/user riêng, không bao giờ phục vụ thư mục sao lưu.

### 4.5 Restore thử (bắt buộc trước cutover, rồi mỗi quý)

Trên máy có khoá bí mật + Docker:

```powershell
docker run -d --name restoretest -e POSTGRES_PASSWORD=x postgres:18-alpine
age -d -i <đường dẫn khoá> <file>.dump.age | docker exec -i restoretest pg_restore -U postgres -d postgres --no-owner
docker exec restoretest psql -U postgres -Atc "select count(*) from \"Task\""
docker rm -f restoretest
```

Số dòng `Task` phải khớp DB thật. Ghi ngày restore thử vào `VPS_MONITORING_CHECKLIST.md` Phụ lục B.

---

## 5. Build và đẩy image RC

GHCR cần token GitHub có quyền `write:packages` (Settings → Developer settings → Personal access tokens):

```powershell
docker login ghcr.io -u lamphuoc-nguyen
```

**API** (trong `hustlytasker-api`, commit `rc-2026-10-a`):

```powershell
docker build -t ghcr.io/lamphuoc-nguyen/hustlytasker-api:rc-2026-10-a .
docker push ghcr.io/lamphuoc-nguyen/hustlytasker-api:rc-2026-10-a
```

**Web** (trong `hustlytasker-web\FE`) — bản **staging** dùng Paddle sandbox:

```powershell
docker build -t ghcr.io/lamphuoc-nguyen/hustlytasker-web:rc-2026-10-a --build-arg NEXT_PUBLIC_PADDLE_ENVIRONMENT=sandbox --build-arg NEXT_PUBLIC_PADDLE_CLIENT_TOKEN=<sandbox client token> .
docker push ghcr.io/lamphuoc-nguyen/hustlytasker-web:rc-2026-10-a
```

⚠️ `NEXT_PUBLIC_*` nướng vào image lúc build ⇒ **production cần image web build riêng** với `NEXT_PUBLIC_PADDLE_ENVIRONMENT=production`
và client token live (tag ví dụ `1.0.0`). Không đặt `NEXT_PUBLIC_API_URL` (rỗng = gọi cùng domain).

**Nguồn build:** image RC/staging build từ commit trên **`dev`** (tag `rc-…`); image **production** build từ tag trên **`main`**
(`v1.0.0`) sau khi PR `dev` → `main` đã merge (§1.4 bước 4) — production không bao giờ chạy một commit chưa qua `main`.

Image API cần cho kiểm tra ImageMagick (`Dockerfile` N52): `docker run --rm --entrypoint magick <image> -list format` — JPEG,
PNG, GIF, WEBP, HEIC, AVIF, TIFF, BMP phải có cờ `r`.

Package GHCR mặc định private ⇒ trên VPS: `docker login ghcr.io` bằng token **chỉ** `read:packages`.

---

## 6. Staging lên

### 6.1 DNS

Bản ghi **A** `staging.hustlytasker.xyz` → `<NEW_IP>`. Nếu domain qua Cloudflare: để **DNS only** (mây xám) khi Caddy xin cert
lần đầu.

### 6.2 Tài khoản sandbox / test (chỉ dùng cho staging)

| Dịch vụ | Cần tạo |
|---|---|
| Paddle | Sandbox: API key, client token, webhook `https://staging.hustlytasker.xyz/api/v1/webhooks/paddle` → secret |
| Mux | Environment **test** riêng: token, signing key, webhook `https://staging.hustlytasker.xyz/api/v1/webhooks/mux` |
| R2 | Bucket `hustly-review-staging` + `hustly-public-staging`, token riêng. **CORS** của `hustly-review-staging` cho origin `https://staging.hustlytasker.xyz` (method PUT/GET/HEAD, header `*`) — thiếu thì upload từ trình duyệt bị chặn |

### 6.3 `.env.staging`

```bash
cd /opt/hustlytasker/deploy/staging
cp env.staging.example .env.staging && chmod 600 .env.staging
docker run --rm caddy:2-alpine caddy hash-password --plaintext '<mật khẩu staging>'
nano .env.staging
```

Hash dán vào `STAGING_AUTH_HASH` **trong nháy đơn**. Sinh `POSTGRES_PASSWORD` (`openssl rand -hex 32`), `JWT_SECRET`
(`openssl rand -base64 48`), `TOKEN_ENCRYPTION_KEY` (`openssl rand -base64 24`) — **khác** production. Kiểm lại: không dòng nào
copy từ `.env` prod; `APP_EMAIL_MOCK`, `SLACK_MOCK`, `WHATSAPP_MOCK`, `INTEGRATION_MOCK` = `true`.

### 6.4 Chạy

```bash
docker login ghcr.io
docker compose --env-file .env.staging -f docker-compose.staging.yml up -d
docker compose --env-file .env.staging -f docker-compose.staging.yml ps
```

Lần đầu DB trống: Flyway chạy V1→V83 (không baseline). `api` phải `healthy`.

### 6.5 Kiểm từ máy Windows

```powershell
curl.exe -s -o NUL -w "%{http_code}`n" https://staging.hustlytasker.xyz/
curl.exe -s -o NUL -w "%{http_code}`n" -u hustly:<mật khẩu> https://staging.hustlytasker.xyz/
curl.exe -sI -u hustly:<mật khẩu> https://staging.hustlytasker.xyz/ | Select-String -Pattern "strict-transport|content-security|x-robots|server:"
curl.exe -s -u hustly:<mật khẩu> https://staging.hustlytasker.xyz/api/auth/refresh -X POST
```

Mong đợi: `401` không mật khẩu · `307`/`200` có mật khẩu · có HSTS + CSP-Report-Only + `noindex`, không `Server` · lệnh cuối trả
JSON lỗi của Spring (không phải trang 404 của Next, không phải 502).

---

## 6b. hustlytasker.com chạy song song trước cutover — CHẾ ĐỘ THỬ (từ 2026-10-13)

Chủ dự án muốn `.com` chạy cùng `.xyz` tới ngày cutover. Đồng bộ chỉ đi được MỘT chiều (`.xyz`/Neon → `.com`, chép đè toàn
bộ — hai schema khác nhau), nên `.com` là **bản thử**: ghi được, nhưng DB bị chép đè lúc 02:00 VN **sáng Chủ nhật hằng tuần** (từ 13/10; trước đó mỗi đêm). Đợt kế: 18/10, 25/10; đêm cutover 31/10 chạy tay lần cuối.

| Thành phần | Chế độ thử | Đêm cutover đổi thành |
|---|---|---|
| Stack | `/opt/hustlytasker` (compose prod), staging **tắt** (volume giữ nguyên) | giữ |
| Dữ liệu | `sync/neon-sync.sh` (repo `deploy/preview/`) chép Neon → DB prod, cron `0 19 * * 6` (thứ Bảy 19:00 UTC = 02:00 VN Chủ nhật); lần đầu 13/10 chạy `--use-dump` 165 s | **gỡ cron**, chạy tay lần cuối, rồi `date -u > /opt/hustlytasker/CUTOVER_DONE` (xem 🔴 dưới bảng) |
| Caddy | `caddy.d/trial-mode.caddy`: chặn đăng ký / mật khẩu / link + lời mời gửi khách / ghi của khách (423). `preview-readonly.caddy.off` = bản chỉ-xem cũ | **xoá file**, `caddy reload` |
| Web | image `hustlytasker-web:trial-2026-10-13b` (banner có nút ✕ nhớ theo trình duyệt, chữ "Chủ nhật hằng tuần"; build `--build-arg NEXT_PUBLIC_TRIAL_MODE=true`, không token Paddle). Đổi `WEB_IMAGE` trong `.env` ⇒ deploy bằng `docker compose up -d --no-deps web`, không thì api bị tạo lại theo | image production (không banner, Paddle live khi có) |
| `.env` khối đầu | `APP_SCHEDULING_ENABLED=false`, `APP_EMAIL_MOCK`/`SLACK_MOCK`/`WHATSAPP_MOCK=true`; `REVIEW_MOCK=false` (từ 13/10, Mux + R2 thật); `MEDIA_MOCK=true` | xoá khối, `SLACK_MOCK=false`, `MEDIA_MOCK=false` |
| Video | **THẬT từ 13/10**: Mux environment Production (token/signing key riêng của `.com`, webhook `https://hustlytasker.com/api/v1/webhooks/mux` chạy song song webhook `.xyz`) + R2 `hustly-review` (CORS thêm origin `.com`). Chủ dự án chấp nhận: xoá trên `.com` xoá file thật của `.xyz`; upload trên `.com` thành rác (vẫn tính phí Mux) sau sync đêm. `.env.bak-before-mux` = bản trước khi bật | giữ |
| Ảnh | kho giả trong RAM (`MEDIA_MOCK=true`) | thật |

🔴 **Cron của sync bắn ĐÚNG đêm cutover.** 31/10/2026 là **thứ Bảy**, nên `0 19 * * 6` = **19:00 UTC thứ Bảy
31/10 = 02:00 VN Chủ nhật 1/11** — vài giờ SAU khi `.com` mở cho người dùng thật. Script `dropdb --force` +
`createdb` DB prod vô điều kiện, và `backup.sh` chạy 19:30 UTC ngay sau đó sẽ sao lưu **bản đã bị xoá**
⇒ mọi thứ người dùng ghi trong đêm đầu tiên không nằm trong bản sao lưu nào. Hai chốt chặn độc lập:

1. **Gỡ cron** trước khi bắt đầu đêm cutover, rồi `crontab -l -u deploy` **đọc lại để chứng minh đã mất** (§9 bước 1b).
2. **Tripwire trong script** (từ 2026-10-28): có `/opt/hustlytasker/CUTOVER_DONE` thì `neon-sync.sh` log
   `REFUSING: cutover done …`, ping Healthchecks `/fail` và `exit 1` **trước** `docker compose stop api` và `dropdb`.
   Bước cuối của đêm cutover là tạo file đó. Muốn ghi đè DB prod lần nữa thì phải xoá file bằng tay — một việc có chủ ý.

⚠️ Script trên VPS **không** tự cập nhật theo repo: sửa `deploy/preview/neon-sync.sh` rồi phải chép tay lên
`/opt/hustlytasker/sync/neon-sync.sh` (giống `deploy.sh`). Diff hai bản trước đêm cutover. **Đo 2026-10-28:** bản trên VPS (sha256 `8c674700…`, 13/10 15:03 UTC) lệch bản repo (`d84d0a10…`) **chỉ ở khối chú thích cron** (hằng đêm → hằng tuần) — không lệch chức năng. ⚠️ Chép TỪ MÁY WINDOWS thì file sang VPS mang CRLF (`core.autocrlf=true`) và bash Linux sẽ lỗi — lấy bằng `git` ngay trên VPS, hoặc `dos2unix neon-sync.sh` sau khi chép, rồi `bash -n` kiểm.


~~Còn mở: role Neon chỉ-đọc `sync_reader` + `sync/sync.env` + cron; `backup.env` trỏ sang stack prod (sudo).~~
> **Đính chính 2026-10-29:** đã xong — cron sync đã chạy 17/10 và 24/10 (UTC) xanh; `backup.env` đã trỏ sang stack prod
> (commit `8440e30`; backup chạy hằng đêm cho tới khi R2 bị chặn 26/10 — N77). ⇒ §9 bước 11 coi như đã làm.

---

## 6c. CD — merge vào `main` là tự deploy (từ 2026-10-13)

| Repo | Kích hoạt | Image |
|---|---|---|
| `hustlytasker-api` | `.github/workflows/cd.yml`: CI (`CI Build & Security Check`) **xanh** trên push vào `main` | `ghcr.io/lamphuoc-nguyen/hustlytasker-api:sha-<7>` + `:main` |
| `hustlytasker-web` | `.github/workflows/cd.yml`: push vào `main` (`next build` trong Dockerfile là bước kiểm duy nhất) | `…/hustlytasker-web:sha-<7>` + `:main`, `NEXT_PUBLIC_*` từ repo Variables |

Job `deploy` (environment `production`) SSH vào `deploy@VPS` bằng key riêng `github-actions-cd`. Key này bị
`authorized_keys` ép `restrict,command="/opt/hustlytasker/deploy.sh"` ⇒ chỉ chạy được script đó (repo: `deploy/cd/deploy.sh`):
khoá chung với `neon-sync.sh` → pull GHCR bằng `GITHUB_TOKEN` của job (DOCKER_CONFIG tạm, VPS không giữ credential) → đổi
`API_IMAGE`/`WEB_IMAGE` trong `.env` → `docker compose up -d --no-deps <svc>` → chờ healthy (api 600 s, web 120 s) → hỏng thì
**tự quay về tag cũ** và job đỏ. Log: `/opt/hustlytasker/deploy.log`. Đã thử 13/10: lệnh lạ / tag xấu bị từ chối; image hỏng
(busybox) → rollback healthy sau 31 s.

- **Bỏ qua khi không đổi code chạy trên server**: api so `src/`, `pom.xml`, `Dockerfile`, `.mvn/`, `mvnw` với commit của lần
  deploy production thành công gần nhất (GitHub Deployments) — không đổi thì job build/deploy bỏ qua (notice trong run). Web: CD
  chỉ chạy khi push đổi `FE/**` (trừ `*.md`) hoặc chính `cd.yml`. Chạy tay luôn deploy. `deploy/cd/deploy.sh` trên VPS **không**
  tự cập nhật theo repo — sửa nó thì chép tay lên `/opt/hustlytasker/deploy.sh`.
- **Rollback tay**: Actions → CD → Run workflow → điền tag cũ (vd. `sha-1a2b3c4`). Chỉ đổi image: migration Flyway bản mới
  đã chạy thì không lùi.
- **Cài đặt GitHub (mỗi repo, chủ dự án)**: Environment `production` (thêm *Required reviewers* nếu gói GitHub cho phép —
  khi đó mỗi lần deploy phải bấm duyệt); secret môi trường `VPS_SSH_KEY` (private key `github_actions_cd`) + `VPS_KNOWN_HOSTS`
  (dòng `ssh-keyscan -t ed25519 165.245.191.236`); variable `VPS_HOST=165.245.191.236`. Package GHCR → *Manage Actions access*
  → thêm repo cùng tên quyền **Write** (package tạo tay trước đây chưa gắn repo ⇒ push bằng `GITHUB_TOKEN` bị 403).
  Repo web thêm Variables `NEXT_PUBLIC_TRIAL_MODE=true` (xoá đêm cutover), `NEXT_PUBLIC_PADDLE_ENVIRONMENT`,
  `NEXT_PUBLIC_PADDLE_CLIENT_TOKEN`.
- `neon-sync.sh` lấy khoá bằng `flock -n`: deploy nào đang chạy đúng 19:00 UTC thứ Bảy làm sync tuần đó **bỏ qua** (log
  "another sync is running") — chạy tay lại nếu gặp.
- Đêm cutover: đổi Variables web (bỏ `NEXT_PUBLIC_TRIAL_MODE`, Paddle production) rồi Run workflow CD của web.

## 7. Tập lần 3 trên VPS (dữ liệu thật, Postgres của VPS)

Mục đích: đo **thời gian thật** cho cửa sổ đóng băng và chạy cả app trên dữ liệu thật (mock bật). Lần 1–2 đo qua Neon từ máy VN.

1. **Branch Neon mới** từ `production` (Neon Console hoặc nhờ Claude), xoá hàng `global-system-settings` **trên branch**, lấy
   connection string **direct** (không pooler).
2. **Dừng api** (DB staging phải trống và không ai ghi):
   ```bash
   cd /opt/hustlytasker/deploy/staging
   docker compose --env-file .env.staging -f docker-compose.staging.yml stop api
   docker compose --env-file .env.staging -f docker-compose.staging.yml exec -T db sh -c 'dropdb -U "$POSTGRES_USER" "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" "$POSTGRES_DB"'
   ```
3. **Dump từ Neon ngay trên VPS** (client Postgres 18 trong container, chuỗi kết nối gõ vào biến, không lưu file):
   ```bash
   read -rs NEON_URL && export NEON_URL
   time docker run --rm -e NEON_URL -v /var/backups/hustlytasker:/out postgres:18-alpine sh -c 'pg_dump -Fc --no-owner --no-privileges "$NEON_URL" -f /out/neon_rehearsal3.custom'
   unset NEON_URL
   ```
4. **Lọc + restore.** Tạo `restore.list` đúng lệnh ở runbook Bước 5 (loại 56 mục) trong `/var/backups/hustlytasker`
   (`pg_restore -l` chạy bằng `docker run --rm -v /var/backups/hustlytasker:/w postgres:18-alpine pg_restore -l /w/neon_rehearsal3.custom > /var/backups/hustlytasker/full.list`).
   `pg_restore -L` cần đọc file dump trực tiếp (không qua ống) ⇒ chạy trong container phụ nối vào mạng của compose staging:
   ```bash
   eval "$(grep -E '^POSTGRES_(USER|DB|PASSWORD)=' .env.staging)"   # KHÔNG `set -a; . ./.env.staging`: dòng có dấu cách (EMAIL_SENDER_NAME) làm bash lỗi
   time docker run --rm --network hustlytasker-staging_default -e PGPASSWORD="$POSTGRES_PASSWORD" -v /var/backups/hustlytasker:/w postgres:18-alpine \
     pg_restore -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --no-privileges --exit-on-error -L /w/restore.list /w/neon_rehearsal3.custom
   docker compose --env-file .env.staging -f docker-compose.staging.yml exec -T db psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
     -c 'ALTER TABLE "Profile" DROP COLUMN "subscriptionId"' -c 'DROP TYPE "EntCodeRole"' \
     -Atc "select count(*) from information_schema.tables where table_schema='public' and table_type='BASE TABLE'"
   ```
   Số bảng phải là **67**.
5. **Migrate bằng chính app**, baseline 1 — thêm tạm vào `.env.staging` (tên biến của Spring **bỏ dấu `-`**, không đổi thành
   `_`: viết `BASELINE_ON_MIGRATE` thì Spring lặng lẽ bỏ qua và Flyway từ chối DB đã có dữ liệu):
   ```
   SPRING_FLYWAY_BASELINEONMIGRATE=true
   SPRING_FLYWAY_BASELINEVERSION=1
   ```
   `docker compose ... up -d api`, theo dõi `docker compose ... logs -f api` tới `Successfully applied 81 migrations`, ghi thời
   gian. **Xoá hai dòng đó** sau khi xong.
6. **Kiểm** (runbook Bước 7 + 9): số dòng khớp Neon branch; `Task.updatedAt` khớp 100%; §1.7 gốc ReviewFolder +
   `VALIDATE CONSTRAINT`; schema so với Flyway-trên-DB-trống.
7. **Xoá dump**: `rm /var/backups/hustlytasker/neon_rehearsal3.custom`. Xoá branch Neon.
8. Ghi thời gian từng bước vào runbook §0.1.

**Kết quả lần tập 3 (2026-10-13, Claude, VPS `hustlytasker-prod-1`):** branch Neon `rehearsal3-vps-2026-10-13`
(`br-long-dawn-ahiaykyn`, chụp 05:36 UTC), xoá G7 trên branch (0 hàng phụ thuộc). Dump 3,0 MB / 643 mục → loại 56 → 587.
Đếm 67 bảng / 34 278 dòng **khớp từng bảng** với branch. Flyway baseline 1 → V83: 81 migration **3,5 s** (chậm nhất V15 1,1 s),
api healthy 62 s. `Task.updatedAt` md5 khớp 100% (1998 dòng, 361 phút). §1.7: 9 gốc đổi khoá, 69 path viết lại; `VALIDATE` OK
(cả khối < 20 ms). Schema so Flyway-trên-DB-trống (`schemaref`): 116 bảng, 1372/1372 cột, 381 index, 1272 constraint, 7 trigger,
15 enum, 4 hàm — khác duy nhất `task_status_known_value` VALIDATED (đúng).

| Bước | Lần 2 (Neon, máy VN) | **Lần 3 (VPS SGP)** |
|---|---|---|
| `pg_dump` từ Neon us-east-1 | 52 s | **~166 s** (độ trễ Mỹ↔SGP; đo từ mốc file) |
| `pg_restore` | 206 s | **4 s** |
| Flyway baseline 1 → V83 | 443 s | **3,5 s** (cả boot app 62 s) |
| §1.7 + `VALIDATE` | < 1 s | < 0,02 s |

⇒ Cửa sổ đóng băng thực tế cho phần DB ≈ **5 phút** (dump + restore + boot + kiểm), chưa tính DNS/smoke test.

Hai lỗi lệnh đã sửa ở trên: (1) container `postgres` ghi file dump là `root` ⇒ dùng thư mục `deploy` sở hữu
(`/opt/hustlytasker/rehearsal`, `chmod 700`) và `chown` qua container; (2) `set -a; . ./.env.staging` vỡ ở dòng có dấu cách.

⚠️ Bước 5 khởi động app trên dữ liệu thật ⇒ scheduler chạy ngay (nhắc deadline, dọn rác…). Trên staging an toàn vì mọi kênh
gửi đang mock — **ghi lại trong log `[DEV EMAIL - NOT SENT]` app định gửi bao nhiêu thư lúc boot**: đó chính là đợt thư thật
sẽ ra ngoài đêm cutover (liên quan G3, §8.3).

---

## 8. Chuẩn bị cutover

### 8.1 Tuần 23–29/10

- [ ] Diễn tập rollback trên staging: snapshot DB → đổi image tag cũ → restore snapshot; ghi thời gian (plan AC6).
- [x] ~~**24/10: hạ TTL** bản ghi A `hustlytasker.xyz`~~ — **KHÔNG LÀM ĐƯỢC và KHÔNG CẦN.** DNS `.xyz` nằm ở tài khoản Vercel **đang bị suspend** (§0.1), không sửa được bản ghi nào; mà `.com` thì đã trỏ về VPS mới từ 13/10 và đang chạy. **Đêm cutover không đổi DNS gì cả** — xem §9 bước 8.
- [ ] PR `dev` → `main` ở cả hai repo (CI xanh) → merge → tag `v1.0.0` trên `main` → image **production** build từ tag đó:
      API + web build với Paddle production (§5, §1.4 bước 4).
      > **Đính chính 2026-10-29:** với CD (§6c) mục này đổi thành: ghi lại **sha `main` đang deploy** (image `sha-<7>` của
      > api + web) lúc đêm cutover làm mốc phát hành/rollback; không PR `dev` → `main`, không tag `v1.0.0`. Web production
      > = đổi Variables web rồi Run workflow CD (§6c dòng cuối).
- [ ] `.env` production trên VPS mới (`/opt/hustlytasker/.env`, `chmod 600`) từ `env.example`: khoá **mới** (Postgres, JWT,
      `TOKEN_ENCRYPTION_KEY`), R2/Mux/Resend/Paddle **live**, mock = false (trừ `WHATSAPP_MOCK` nếu chưa có khoá Meta),
      `BILLING_ENFORCEMENT_START` rỗng. Sao lưu `.env` mã hoá (`age`) lên R2 — mất `.env` = mất `TOKEN_ENCRYPTION_KEY`.
- [ ] Webhook Mux/Paddle production trỏ `https://hustlytasker.xyz/api/v1/webhooks/...` (cùng domain, không đổi nếu đã đúng).
- [ ] CORS bucket R2 production cho origin `https://hustlytasker.xyz`.
- [ ] Google Cloud Console: redirect URI `https://hustlytasker.xyz/login/oauth2/code/google` và
      `/api/v1/integrations/google/callback` có sẵn.
- [ ] Tập lần cuối (§7) với branch Neon mới nhất; go/no-go ký (plan Phase 8).
- [ ] Email báo bảo trì tối 31/10 cho người dùng đang hoạt động.

### 8.2 Ngày 30/10 (chủ dự án)

- [ ] **Xoá hàng `Task` `global-system-settings` trên Neon prod** (`agency_manager/scripts/delete-frame-credential-row.ts --apply`)
      — còn hàng này thì V72 thất bại (runbook §0.1).
      ↳ **Rà 2026-10-28: lý do V72 không còn áp dụng.** `neon-sync.sh` đã xoá hàng này trên **bản sao** trước Flyway
      (dòng `DELETE FROM "Task" WHERE id = 'global-system-settings'`), và hai lần sync 17/10, 24/10 qua V72 bình thường.
      Bỏ mục này thì bớt được lần ghi DUY NHẤT đã lên lịch vào Neon prod (luật an toàn §0.4 số 3).
- [ ] Chốt lương tháng 10 ở hệ cũ (kỳ lương sang hệ mới ở trạng thái OPEN).
- [ ] Profile đang trả tiền ở hệ cũ: chuẩn bị override / trial (runbook §5, F17 D12 bước 2).
- [ ] Restore thử bản sao lưu gần nhất (§4.5).

### 8.3 Việc còn mở cần quyết trước cutover

| Mục | Vì sao |
|---|---|
| **G3** — email trùng | Hệ cũ còn gửi thư; khi hệ mới chạy prod, thư nhắc/giao task có thể đi hai lần trong đêm chuyển. Tắt nguồn gửi của hệ cũ đúng lúc đóng băng |
| Thư lúc boot | Từ log §7 bước 5: nếu boot đầu tiên gửi hàng loạt thư (deadline quá hạn…), quyết định chấp nhận / tạm tắt scheduler đó. **Lần tập 3 (13/10, boot 05:45:56 → 06:07:46 UTC, đủ một vòng mọi job theo giờ):** 0 `[DEV EMAIL - NOT SENT]`, 0 `Notification` mới, 0 `Task` bị chạm, 0 ERROR (ngoài thông báo billing-mock). Đo lại ở lần tập cuối — cuối tháng có thể nhiều deadline hơn |
| Kế hoạch review code + E2E | Plan Phase 2 + §8.3 — ~~chưa bắt đầu~~ **Đính chính 2026-10-29:** đã làm — các đợt review đã merge vào `main` (PR #38/#39 review-v2/v3, #58, #61, #66 review/payment); bộ e2e 14 luồng chạy 2026-10-28: 332 PASS / 0 FAIL (`E2E_BILLING_FIX_CHECKLIST.md` E1). Còn mở: D1–D6 (sandbox của chủ dự án) |
| **Digest DAILY gửi lại thông báo CŨ** (rà 2026-10-28) | `findUndeliveredForDigest` **không có cửa sổ thời gian**: nhặt MỌI `Notification` có `emailSentAt IS NULL`, chưa lưu trữ, cũ nhất trước, 50 dòng/lượt, cho người đặt `emailDigestMode` = `HOURLY`/`DAILY` (mặc định `REALTIME`). Hàng nghìn thông báo của hệ cũ mang sang sẽ được kể lại. Lần tập 3 đo "0 thư lúc boot" trong cửa sổ 05:45–06:07 UTC — **có** lượt HOURLY (06:05) nhưng **không** có lượt DAILY (chỉ chạy 01:05 UTC = **08:05 VN**) ⇒ con số 0 không phủ người nhận DAILY. Lượt DAILY đầu tiên sau cutover: **08:05 VN Chủ nhật 1/11**. Đo trước: câu đếm dưới bảng. Nếu muốn chặn: ngay sau restore, đánh dấu thông báo cũ là chỉ-trong-app (đúng cơ chế `IN_APP_ONLY` mà code đã dùng — nhật ký vẫn ghi trung thực NOT_SENT, chuông trong app không đổi). Nhắc hạn chót (C3) và nhắc task đứng yên (T5) **không** gây đợt thư: cả hai TẮT mặc định cho mọi workspace từ V70 |
| **Tắt HẲN hệ cũ lúc đóng băng, không chỉ trang bảo trì** (G3, rà 2026-10-28) | Mọi email của hệ cũ đi từ server action + 8 cron (`send-digest`, `check-deadline` mỗi giờ; `billing-sweep`, `review-janitor`, `hard-delete-*`… mỗi ngày — `agency_manager/vercel.json`). Trang bảo trì ở nginx chặn người dùng nhưng **không** chặn một cron gọi thẳng vào container. Sau cutover cron cũ còn sống thì: thư nhắc trùng với hệ mới, và `review-janitor` có thể xoá asset Mux mà `.com` đang dùng (chung environment Mux, §6b). ⇒ Trên VPS cũ: `docker stop` container app **và** gỡ mọi `crontab`/`systemd timer` gọi `/api/cron/*`. Làm vậy thì G3 mục 1 (`notify.ts`) tự đóng — không còn process nào để gửi |


Đếm người sẽ nhận digest thông báo cũ (chỉ đọc; chạy trên DB `.com` hiện tại — bản Neon 25/10 + migration, xấp xỉ đủ):

```sql
SELECT p."emailDigestMode", count(DISTINCT p."userId") AS users, count(n.id) AS pending
FROM "NotificationPreference" p JOIN "Notification" n ON n."userId" = p."userId"
WHERE p."emailEnabled" AND p."emailDigestMode" IN ('HOURLY', 'DAILY')
  AND n."emailSentAt" IS NULL AND n."isArchived" = false
  AND (n.metadata ->> 'delivery') IS DISTINCT FROM 'IN_APP_ONLY'
GROUP BY 1;
```

Chặn (chỉ nếu chủ dự án quyết; chạy đêm cutover ngay sau restore, TRƯỚC khi bật `APP_SCHEDULING_ENABLED`):

```sql
UPDATE "Notification" SET metadata = coalesce(metadata, '{}'::jsonb) || '{"delivery":"IN_APP_ONLY"}'::jsonb
WHERE "emailSentAt" IS NULL;
```

---

## 9. Đêm cutover (31/10) — tóm tắt, chi tiết ở `NEON_DATA_MIGRATION_RUNBOOK.md`

1. Trên VPS mới: `docker compose ... down -v` **staging** (giải phóng 80/443 và RAM).
   > **Đính chính 2026-10-29:** staging đã tắt từ 13/10 (§6b: "staging **tắt** (volume giữ nguyên)"), nên bước này thường
   > không còn gì để làm. `-v` **mâu thuẫn** với §6b (giữ volume) — khuyên dùng `down` **không** `-v`, trừ khi chủ dự án
   > quyết xoá dữ liệu staging.
1b. **Gỡ cron sync — việc ĐẦU TIÊN của đêm, trước cả khi đóng băng** (31/10 là thứ Bảy: cron `0 19 * * 6` sẽ bắn
    02:00 VN 1/11, tức sau khi hệ mới đã nhận ghi thật — xem 🔴 ở §6b):
    ```bash
    crontab -l -u deploy | grep -v neon-sync.sh | crontab -u deploy -
    crontab -l -u deploy            # đọc lại: KHÔNG còn dòng neon-sync.sh
    ```
2. **Đóng băng hệ cũ** (VPS cũ): bật trang bảo trì ở nginx **VÀ** `docker stop agency_manager_web` + gỡ cron `/api/cron/*` (bắt buộc cả hai — §8.3, rà 2026-10-28; trang 503 tĩnh), xác nhận
   không còn kết nối ghi vào Neon (`pg_stat_activity`).
3. Preflight trên Neon prod (runbook Bước 1) — so với lần tập cuối.
4. `pg_dump` **Neon prod** (direct) trên VPS mới (§7 bước 3) → lưu bản mã hoá `age` lên R2 làm **bản lưu trữ cuối của Neon**.
   ⚠️ **Đừng lấy bản lưu trữ cuối bằng cách "chạy `neon-sync.sh` bằng tay"** (rà 2026-10-28): script **xoá** file dump
   của chính nó khi xong (`neon-sync.sh` dòng cuối `rm -f "$DUMP"`), nên chạy trơn thì bản chụp cuối cùng của Neon
   biến mất. Làm theo thứ tự: (1) `pg_dump` ra file **riêng**, ví dụ `/opt/hustlytasker/sync/neon-final-20261031.custom`;
   (2) mã hoá `age` + đẩy lên R2 + kéo một bản về máy Windows, kiểm mở được; (3) `neon-sync.sh --use-dump <file đó>` —
   nhánh `--use-dump` **chép** file vào chỗ làm việc rồi chỉ xoá bản chép, bản gốc còn nguyên. Bước 5–7b bên dưới chính
   là những gì script làm tự động (đã chạy xanh 17/10 và 24/10), nên dùng script thay vì gõ tay từng bước.
   Bước (2) cần **R2 hoạt động** — tới 28/10 R2 đang tắt vì chưa thanh toán.
5. Khởi động **chỉ** `db` của stack prod (`/opt/hustlytasker`), restore có lọc (runbook Bước 5), xoá 2 thứ thừa, đếm số dòng.
6. Thêm tạm `SPRING_FLYWAY_BASELINEONMIGRATE=true` + `SPRING_FLYWAY_BASELINEVERSION=1` vào `.env`, `up -d` cả stack
   (Caddy cần DNS đã trỏ về máy mới mới xin được cert — xem bước 8 · **Đính chính 2026-10-29:** cert Caddy cho
   `hustlytasker.com` đã có từ 13/10, không đổi DNS gì — vế này không còn là điều kiện), đợi Flyway xong, xoá hai dòng.
   **Khối `.env` phải đổi khi mở `.com` thành production** (đọc trên VPS 2026-10-28, chỉ tên biến + cờ):
   `APP_SCHEDULING_ENABLED=false` → `true` · `APP_EMAIL_MOCK=true` → `false` · `SLACK_MOCK=true` → `false` ·
   `MEDIA_MOCK=true` → `false` (cần R2 đã thanh toán + đủ `MEDIA_R2_*`) · `WHATSAPP_MOCK=true` giữ nếu chưa có khoá Meta ·
   **`BILLING_MOCK=true` → `false` chỉ khi Paddle live đã duyệt cho `.com` (G8)** — bảng §6b không nhắc dòng này. Để
   `true` thì an toàn (prod từ chối mọi webhook giả, G10) nhưng không thu được tiền.
7. Runbook Bước 9: §1.7 ReviewFolder, `VALIDATE`, `updatedAt` khớp, schema khớp. Sao lưu ngay (`backup.sh`) — mốc "sau migrate".
7b. **Ảnh Vercel Blob → R2** (hệ cũ lưu avatar / QR thanh toán / logo / banner ở Vercel Blob `umihqfq1tpwcul3m`, nằm trong
    tài khoản Vercel đã bị suspend). 13/10 đã chép 43/43 file (sha256 khớp) vào `hustly-public/legacy-blob/<tên file>`.
    Đêm cutover: chép lại phần mới (cùng vòng `rclone copyurl … P:hustly-public/legacy-blob/$n` trên danh sách URL lấy từ DB vừa
    restore — file đã có thì ghi đè, vô hại), rồi đổi link:
    ```sql
    BEGIN;
    UPDATE "User" SET "avatarUrl" = replace("avatarUrl", 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/', 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/') WHERE "avatarUrl" LIKE 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/%';
    UPDATE "User" SET "paymentQrUrl" = replace("paymentQrUrl", 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/', 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/') WHERE "paymentQrUrl" LIKE 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/%';
    UPDATE "Profile" SET "logoUrl" = replace("logoUrl", 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/', 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/') WHERE "logoUrl" LIKE 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/%';
    UPDATE "Profile" SET "bannerUrl" = replace("bannerUrl", 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/', 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/') WHERE "bannerUrl" LIKE 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/%';
    UPDATE "Notification" SET "avatarUrl" = replace("avatarUrl", 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/', 'https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/') WHERE "avatarUrl" LIKE 'https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/%';
    COMMIT;
    ```
    Kiểm: không còn cột nào chứa `blob.vercel-storage.com` (lúc tập 13/10: 27 QR + 13 avatar + 1 logo + 1 banner + 1657 Notification).
    Đã kiểm 13/10: `User`/`Profile`/`Notification` không có trigger nào (7 trigger đều trên `Task`) ⇒ các UPDATE này không
    đổi `updatedAt`. Thấy migration mới thêm trigger cho ba bảng này thì kiểm lại.
8. ~~**Đổi bản ghi A** `hustlytasker.xyz`~~ — **BỎ (2026-10-28).** Hệ mới đã sống trên `hustlytasker.com` từ 13/10, cert Caddy đã có; không có bản ghi nào cần đổi. Và `.xyz` thì **không thể** trỏ đi đâu: DNS của nó ở tài khoản Vercel bị suspend (§0.1). ⇒ Người dùng `.xyz` phải được **báo bằng email** (§8.1) rằng hệ thống chuyển sang `hustlytasker.com`; `.xyz` chỉ còn phục vụ trang bảo trì ở VPS cũ cho tới khi xoá máy (§10). Hệ quả: **không còn đường rollback bằng DNS** — rollback = bật lại app cũ trên VPS cũ ở `.xyz` và nói người dùng quay về đó.
9. Smoke test (runbook Bước 10) từ máy bạn và một mạng khác (4G).
10. ~~Mở lại: gỡ trang bảo trì của VPS cũ — **không** bật lại app cũ ghi vào Neon.~~
    > **Đính chính 2026-10-29:** mâu thuẫn với bước 8 (quyết sau, 2026-10-28). Theo bước 8: **giữ** trang bảo trì của `.xyz`
    > trên VPS cũ (báo người dùng chuyển sang `hustlytasker.com`) cho tới khi xoá máy (§10); "mở lại" = mở `.com` cho người
    > dùng thật. **Không** bật lại app cũ ghi vào Neon.
11. Đổi `backup.env` sang stack prod (`COMPOSE_DIR=/opt/hustlytasker`, `COMPOSE_FILE=docker-compose.yml`, `ENV_FILE=` rỗng).
    > **Đính chính 2026-10-29:** đã làm (commit `8440e30`; backup chạy hằng đêm trên stack prod cho tới khi R2 bị chặn 26/10 —
    > N77). Đêm cutover chỉ cần kiểm lại.
12. **Khoá sync lại — việc CUỐI CÙNG của đêm**, sau khi smoke test xanh:
    ```bash
    date -u > /opt/hustlytasker/CUTOVER_DONE
    /opt/hustlytasker/sync/neon-sync.sh ; echo "exit=$?"   # phải in REFUSING: cutover done … và exit=1
    ```
    Từ đây `neon-sync.sh` không thể chép đè DB prod nữa (tripwire trong script, §6b). Cron đã gỡ ở bước 1b —
    đây là chốt thứ hai, cố ý trùng lặp: một dòng cron bị bỏ quên không được phép xoá dữ liệu thật.

**Rollback** (trước khi có ghi thật đáng kể trên hệ mới) — **không còn là đổi DNS** (bước 8): `.xyz` vẫn trỏ VPS cũ suốt, nên rollback = gỡ trang bảo trì và bật lại `agency_manager_web` trên VPS cũ, đưa `.com` về trang bảo trì, rồi báo người dùng quay lại `.xyz` — Neon
chưa bị sửa gì kể từ lúc đóng băng. Sau khi người dùng đã ghi nhiều trên hệ mới, rollback = mất dữ liệu mới ⇒ chỉ dùng khi sự cố
nặng và có quyết định của chủ dự án.

---

## 10. Sau cutover (~2 tuần) — cắt Neon, xoá VPS cũ

- [ ] Theo dõi: Healthchecks xanh mỗi đêm, RAM/disk VPS (`VPS_MONITORING_CHECKLIST.md`), log lỗi.
- [ ] Restore thử một bản sao lưu của hệ mới (§4.5).
- [ ] **Lưu trữ Neon**: dump cuối (bước 9.4) đã nằm trên R2 + máy bạn, mã hoá — xác nhận mở được bằng khoá `age`.
- [ ] Xoá branch Neon còn lại (`dual link database` có 2 DB tập), rồi **xoá project Neon / hạ gói** → hết 20–25 USD/tháng.
- [ ] Xoá VPS cũ (`ubuntu-s-1vcpu-2gb-nyc1`) → hết 12 USD/tháng. Trước khi xoá: lấy `docker-compose`/nginx config của hệ cũ nếu
      muốn giữ làm tham khảo.
- [ ] Dỡ hạ tầng sync: xoá `/opt/hustlytasker/sync/` (gồm `sync.env`), xoá role Neon chỉ-đọc `sync_reader`, xoá check Healthchecks của sync. **Giữ lại** `/opt/hustlytasker/CUTOVER_DONE`.
- [ ] Xoá biến môi trường `REHEARSAL_SRC_URL` / `REHEARSAL_DST_URL` trên máy Windows
      (`reg delete HKCU\Environment /F /V REHEARSAL_SRC_URL`, tương tự cho `_DST_`).
- [x] ~~Nâng TTL DNS về lại 3600 s~~ — bỏ, TTL `.xyz` chưa từng hạ được (§8.1).
