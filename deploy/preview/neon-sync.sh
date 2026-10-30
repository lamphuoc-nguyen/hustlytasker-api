#!/usr/bin/env bash
# Đồng bộ một chiều Neon (hệ cũ) -> Postgres của stack prod (hustlytasker.com, CHẾ ĐỘ XEM TRƯỚC) — PREPARATION_RUNBOOK §6b.
# Chính quy trình đã tập ở §7 (lần tập 3: khớp 67 bảng / 34 278 dòng, updatedAt 100%, schema 1372/1372 cột), tự động:
#   pg_dump Neon (role CHỈ ĐỌC) -> lọc 9 bảng hệ cũ -> DB prod tạo lại TRỐNG -> restore -> xoá đồ thừa + hàng G7 TRÊN BẢN SAO
#   -> app boot với Flyway baseline 1 -> §1.7 ReviewFolder + VALIDATE -> link ảnh Vercel Blob -> R2 -> kiểm -> ping Healthchecks.
# Neon KHÔNG bao giờ bị ghi. Mỗi lần chạy GHI ĐÈ TOÀN BỘ DB prod — chỉ dùng trước cutover. ĐÊM CUTOVER: gỡ cron của script này.
#
# Cron (user deploy), thứ Bảy 19:00 UTC = 02:00 VN sáng Chủ nhật, trước backup.sh 19:30 UTC. Hằng tuần từ 2026-10-13
# (chủ dự án: dữ liệu thử phải sống quá một ngày; trước đó là hằng đêm `0 19 * * *`):
#   0 19 * * 6 /opt/hustlytasker/sync/neon-sync.sh >> /opt/hustlytasker/sync/sync.log 2>&1
# Chạy tay với một file dump có sẵn (bỏ qua bước dump):  neon-sync.sh --use-dump /đường/dẫn/file.custom
#
# Cấu hình: /opt/hustlytasker/sync/sync.env (chmod 600):
#   NEON_SYNC_URL=postgresql://<role chỉ đọc>:<mật khẩu>@<host KHÔNG -pooler>/neondb?sslmode=require
#   SYNC_HC_URL=https://hc-ping.com/<uuid>     (tuỳ chọn)
set -euo pipefail

STACK=/opt/hustlytasker
W=$STACK/sync
DUMP=$W/neon_sync.custom
BLOB_PREFIX='https://umihqfq1tpwcul3m.public.blob.vercel-storage.com/'
R2_PUBLIC='https://pub-3a1708b681d349f19f4e3e4b50883f37.r2.dev/legacy-blob/'
EXPECT_EXCLUDED=56
# Sàn số migration Flyway áp dụng từ baseline 1. Đo thật trong sync.log: 17/10 = 94 (tới v98), 24/10 = 96 (tới v100); origin/main 2026-10-28 có 98 file ⇒ 97. Số này chỉ tăng ⇒ để sàn thấp hơn thực tế là đủ.
EXPECT_MIGRATIONS=90
PG_IMAGE=postgres:18-alpine

USE_DUMP=""
[ "${1:-}" = "--use-dump" ] && USE_DUMP="${2:?--use-dump cần đường dẫn file}"

mkdir -p "$W"; chmod 700 "$W"
exec 9>"$W/.lock"; flock -n 9 || { echo "$(date -u +%FT%TZ) another sync is running"; exit 1; }

SYNC_HC_URL=""; NEON_SYNC_URL=""
[ -f "$W/sync.env" ] && . "$W/sync.env"
hc() { [ -n "$SYNC_HC_URL" ] && curl -fsS -m 10 --retry 3 "${SYNC_HC_URL}$1" >/dev/null || true; }
log() { echo "$(date -u +%FT%TZ) $*"; }
# Chốt chặn sau cutover: có $STACK/CUTOVER_DONE thì script TỪ CHỐI chạy — chốt thứ hai, độc lập với việc gỡ cron.
# Phải đứng TRƯỚC mọi tác dụng phụ (trước `docker compose stop api` và `dropdb`). Đêm cutover, bước cuối:
#   date -u > /opt/hustlytasker/CUTOVER_DONE
# Muốn ghi đè DB prod lần nữa thì xoá file đó bằng tay — một việc có chủ ý, không phải một dòng cron bị bỏ quên.
if [ -e "$STACK/CUTOVER_DONE" ]; then
    log "REFUSING: cutover done ($(head -1 "$STACK/CUTOVER_DONE" 2>/dev/null)) — xoá $STACK/CUTOVER_DONE nếu thật sự muốn ghi đè DB prod"
    hc /fail
    exit 1
fi

cd "$STACK"
cleanup_baseline() { sed -i '/^SPRING_FLYWAY_BASELINEONMIGRATE=/d; /^SPRING_FLYWAY_BASELINEVERSION=/d' "$STACK/.env"; }
trap 'cleanup_baseline; log "SYNC FAILED (line $LINENO)"; hc /fail' ERR
hc /start
T0=$(date +%s)

eval "$(grep -E '^POSTGRES_(USER|DB|PASSWORD)=' .env)"
docker compose up -d db redis >/dev/null 2>&1
for i in $(seq 1 30); do [ "$(docker compose ps db --format '{{.Health}}')" = healthy ] && break; sleep 2; done
PSQL=(docker compose exec -T db psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At)
NET="$(docker compose ps -q db | xargs docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}}{{end}}')"

# 1. Dump (role chỉ đọc; chuỗi kết nối không bao giờ in ra)
if [ -z "$USE_DUMP" ]; then
    [ -n "$NEON_SYNC_URL" ] || { log "NEON_SYNC_URL missing in $W/sync.env"; false; }
    s=$(date +%s); rm -f "$DUMP"
    # Container chạy quyền mặc định: dưới UID của deploy, libpq dừng với "local user with ID 1000 does not exist"
    # (image không có user đó). Dump xong trả file về cho deploy. `-e NEON_SYNC_URL` cần biến đã export.
    export NEON_SYNC_URL
    docker run --rm -e NEON_SYNC_URL -e OWNER="$(id -u):$(id -g)" -v "$W":/out "$PG_IMAGE" \
        sh -c 'pg_dump -Fc --no-owner --no-privileges "$NEON_SYNC_URL" -f /out/neon_sync.custom && chown "$OWNER" /out/neon_sync.custom'
    unset NEON_SYNC_URL
    log "dump ok $(stat -c %s "$DUMP") bytes in $(( $(date +%s)-s ))s"
else
    cp "$USE_DUMP" "$DUMP"; log "using existing dump $USE_DUMP"
fi
chmod 600 "$DUMP"

# 2. Danh sách restore: bỏ 9 bảng hệ cũ (runbook Neon Bước 5). Lệch số mục loại ⇒ dừng, không đoán.
docker run --rm -v "$W":/w "$PG_IMAGE" pg_restore -l /w/neon_sync.custom > "$W/full.list"
EX='"?(Subscription|SubscriptionOrder|SubscriptionPayment|RedemptionCode|CodeRedemption|EntVideo|EntSubtitle|EntUploadSession|EntAccessCode)"?'
grep -E "^[0-9]+; [0-9]+ [0-9]+ (TABLE|TABLE DATA|SEQUENCE|SEQUENCE SET|SEQUENCE OWNED BY|DEFAULT|CONSTRAINT|FK CONSTRAINT|INDEX|TRIGGER|POLICY|COMMENT) public $EX( |\$)" "$W/full.list" > "$W/excluded.list"
grep -E " INDEX public ${EX}_" "$W/full.list" >> "$W/excluded.list" || true
grep -E "FK CONSTRAINT public \"?Profile\"? \"?Profile_subscriptionId_fkey\"?" "$W/full.list" >> "$W/excluded.list"
grep -vxF -f "$W/excluded.list" "$W/full.list" > "$W/restore.list"
n=$(wc -l < "$W/excluded.list")
[ "$n" -eq "$EXPECT_EXCLUDED" ] || { log "excluded=$n expected $EXPECT_EXCLUDED — Neon schema changed, read $W/excluded.list"; false; }

# 3. DB prod TRỐNG + restore (api dừng trong lúc này)
docker compose stop api
docker compose exec -T db sh -c 'dropdb -U "$POSTGRES_USER" --if-exists --force "$POSTGRES_DB" && createdb -U "$POSTGRES_USER" "$POSTGRES_DB"'
s=$(date +%s)
docker run --rm --network "$NET" -e PGPASSWORD="$POSTGRES_PASSWORD" -v "$W":/w "$PG_IMAGE" \
    pg_restore -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --no-privileges --exit-on-error -L /w/restore.list /w/neon_sync.custom
log "restore ok in $(( $(date +%s)-s ))s"
"${PSQL[@]}" -c 'ALTER TABLE "Profile" DROP COLUMN "subscriptionId"' -c 'DROP TYPE "EntCodeRole"' \
    -c "DELETE FROM \"Task\" WHERE id = 'global-system-settings'" >/dev/null
tables=$("${PSQL[@]}" -c "select count(*) from information_schema.tables where table_schema='public' and table_type='BASE TABLE'")
[ "$tables" -eq 67 ] || { log "tables after restore=$tables expected 67"; false; }
tasks_before=$("${PSQL[@]}" -c 'select count(*) from "Task"')
updated_before=$("${PSQL[@]}" -c "SET TIME ZONE 'UTC'; select md5(string_agg(id || '|' || to_char(\"updatedAt\", 'YYYY-MM-DD\"T\"HH24:MI:SS.US'), ',' ORDER BY id)) from \"Task\"" | tail -1)

# 4. Flyway baseline 1 -> V mới nhất, chạy bằng chính app
printf 'SPRING_FLYWAY_BASELINEONMIGRATE=true\nSPRING_FLYWAY_BASELINEVERSION=1\n' >> .env
docker compose up -d api
for i in $(seq 1 120); do h=$(docker compose ps api --format '{{.Health}}'); [ "$h" = healthy ] && break; [ "$h" = unhealthy ] && break; sleep 5; done
[ "$h" = healthy ] || { log "api not healthy after migrate (health=$h)"; docker compose logs --tail 80 api; false; }
# "api healthy" một mình KHÔNG chứng minh Flyway đã chạy: viết sai tên biến baseline (BASELINE_ON_MIGRATE thay vì
# BASELINEONMIGRATE) thì Spring lặng lẽ bỏ qua, app vẫn healthy, mà DB vẫn nguyên schema Neon. Phải đếm.
applied=$(docker compose logs api 2>&1 | grep -oE "Successfully applied [0-9]+ migrations[^(]*" | tail -1)
# `|| true`: grep không khớp + pipefail sẽ giết script trước khi kịp in lý do ở dòng dưới.
applied_n=$(printf '%s' "$applied" | grep -oE '[0-9]+' | head -1 || true)
[ -n "$applied_n" ] || { log "Flyway: log api không có 'Successfully applied' — baseline không chạy, DB còn là schema Neon"; false; }
[ "$applied_n" -ge "$EXPECT_MIGRATIONS" ] || { log "Flyway applied=$applied_n, chờ >= $EXPECT_MIGRATIONS — chuỗi migration ngắn bất thường"; false; }
log "$applied"
cleanup_baseline

# 5. §1.7 gốc ReviewFolder + VALIDATE + link ảnh Blob -> R2 (một transaction)
"${PSQL[@]}" >/dev/null <<SQL
BEGIN;
UPDATE "ReviewFolder" SET "systemKey" = "systemKey" || ':root' WHERE "parentId" IS NULL AND "systemKey" = 'ws:' || "workspaceId";
WITH RECURSIVE t(id, path, depth) AS (
    SELECT id, '/'::text, 0 FROM "ReviewFolder" WHERE "parentId" IS NULL
    UNION ALL
    SELECT c.id, CASE WHEN t.path = '/' THEN '/' || c.name ELSE t.path || '/' || c.name END, t.depth + 1
      FROM "ReviewFolder" c JOIN t ON c."parentId" = t.id WHERE t.depth < 100)
UPDATE "ReviewFolder" f SET path = t.path, depth = t.depth FROM t WHERE f.id = t.id;
ALTER TABLE "Task" VALIDATE CONSTRAINT task_status_known_value;
UPDATE "User" SET "avatarUrl" = replace("avatarUrl", '$BLOB_PREFIX', '$R2_PUBLIC') WHERE "avatarUrl" LIKE '$BLOB_PREFIX%';
UPDATE "User" SET "paymentQrUrl" = replace("paymentQrUrl", '$BLOB_PREFIX', '$R2_PUBLIC') WHERE "paymentQrUrl" LIKE '$BLOB_PREFIX%';
UPDATE "Profile" SET "logoUrl" = replace("logoUrl", '$BLOB_PREFIX', '$R2_PUBLIC') WHERE "logoUrl" LIKE '$BLOB_PREFIX%';
UPDATE "Profile" SET "bannerUrl" = replace("bannerUrl", '$BLOB_PREFIX', '$R2_PUBLIC') WHERE "bannerUrl" LIKE '$BLOB_PREFIX%';
UPDATE "Notification" SET "avatarUrl" = replace("avatarUrl", '$BLOB_PREFIX', '$R2_PUBLIC') WHERE "avatarUrl" LIKE '$BLOB_PREFIX%';
COMMIT;
SQL

# 6. Ảnh mới trên Blob kể từ lần trước: chép những file R2 chưa có (đọc danh sách từ chính dump vừa restore — bản Neon).
docker run --rm -v "$W":/w "$PG_IMAGE" pg_restore -a -f - /w/neon_sync.custom \
    | grep -oE "${BLOB_PREFIX//./\\.}[A-Za-z0-9._-]+" | sort -u > "$W/blob-urls.txt" || true
export RCLONE_CONFIG_P_TYPE=s3 RCLONE_CONFIG_P_PROVIDER=Cloudflare RCLONE_CONFIG_P_REGION=auto RCLONE_CONFIG_P_NO_CHECK_BUCKET=true
RCLONE_CONFIG_P_ACCESS_KEY_ID="$(grep '^MEDIA_R2_ACCESS_KEY_ID=' .env | cut -d= -f2-)"; export RCLONE_CONFIG_P_ACCESS_KEY_ID
RCLONE_CONFIG_P_SECRET_ACCESS_KEY="$(grep '^MEDIA_R2_SECRET_ACCESS_KEY=' .env | cut -d= -f2-)"; export RCLONE_CONFIG_P_SECRET_ACCESS_KEY
RCLONE_CONFIG_P_ENDPOINT="https://$(grep '^MEDIA_R2_ACCOUNT_ID=' .env | cut -d= -f2-).r2.cloudflarestorage.com"; export RCLONE_CONFIG_P_ENDPOINT
have=$(rclone lsf P:hustly-public/legacy-blob/ -q 2>/dev/null || true); copied=0
while read -r u; do
    [ -n "$u" ] || continue; f=${u##*/}
    grep -qxF "$f" <<<"$have" && continue
    rclone copyurl "$u" "P:hustly-public/legacy-blob/$f" --header-upload "Content-Type: image/webp" \
        --header-upload "Cache-Control: public, max-age=31536000, immutable" -q && copied=$((copied+1))
done < "$W/blob-urls.txt"
log "blob images: $(wc -l < "$W/blob-urls.txt") referenced, $copied newly copied to R2"

# 7. Kiểm
tasks_after=$("${PSQL[@]}" -c 'select count(*) from "Task"')
updated_after=$("${PSQL[@]}" -c "SET TIME ZONE 'UTC'; select md5(string_agg(id || '|' || to_char(\"updatedAt\", 'YYYY-MM-DD\"T\"HH24:MI:SS.US'), ',' ORDER BY id)) from \"Task\"" | tail -1)
left=$("${PSQL[@]}" -c "select (select count(*) from \"User\" where \"avatarUrl\" like '%blob.vercel-storage.com%' or \"paymentQrUrl\" like '%blob.vercel-storage.com%') + (select count(*) from \"Profile\" where \"logoUrl\" like '%blob.vercel-storage.com%' or \"bannerUrl\" like '%blob.vercel-storage.com%')")
oldroots=$("${PSQL[@]}" -c "select count(*) from \"ReviewFolder\" where \"parentId\" is null and \"systemKey\" not like '%:root'")
[ "$tasks_after" = "$tasks_before" ] || { log "Task count $tasks_before -> $tasks_after"; false; }
[ "$updated_after" = "$updated_before" ] || { log "Task.updatedAt changed by migrations"; false; }
[ "$left" -eq 0 ] && [ "$oldroots" -eq 0 ] || { log "blob links left=$left, old roots=$oldroots"; false; }

# 8. Boot lại api không còn biến baseline (container đang chạy vẫn mang chúng trong env); web + caddy lên nếu chưa.
docker compose up -d >/dev/null 2>&1
for i in $(seq 1 60); do [ "$(docker compose ps api --format '{{.Health}}')" = healthy ] && break; sleep 5; done
rm -f "$DUMP"
log "SYNC OK tasks=$tasks_after in $(( $(date +%s)-T0 ))s"
hc ""
