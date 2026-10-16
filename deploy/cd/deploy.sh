#!/usr/bin/env bash
# CD — đổi image của MỘT service trên VPS rồi chờ healthy; hỏng thì tự quay về image cũ. PREPARATION_RUNBOOK §6c.
# Cài: copy vào /opt/hustlytasker/deploy.sh (chmod 700, user deploy). GitHub Actions gọi qua SSH bằng key riêng, khoá
# trong ~/.ssh/authorized_keys của deploy:
#   restrict,command="/opt/hustlytasker/deploy.sh" ssh-ed25519 AAAA... github-actions-cd
# nên key đó CHỈ chạy được script này. Tham số đến từ SSH_ORIGINAL_COMMAND ("api sha-1a2b3c4"); stdin = 2 dòng
# <github actor> / <GITHUB_TOKEN của job> để pull GHCR bằng một DOCKER_CONFIG tạm (token chết khi job xong, VPS không
# giữ credential nào). Chạy tay trên VPS: ./deploy.sh api sha-1a2b3c4 </dev/null (image phải pull được hoặc có sẵn).
#
# Dùng chung khoá với sync/neon-sync.sh: deploy không bao giờ chạy giữa lúc sync đang chép đè DB và restart api.
# Rollback chỉ đổi image — migration Flyway mà bản mới đã chạy thì KHÔNG lùi lại (bản cũ bỏ qua migration "tương lai").
set -euo pipefail
# Mất SSH (runner bị cắt mạng) không được giết script giữa lúc đã đổi image mà chưa kiểm health / rollback.
trap '' HUP PIPE

ROOT=/opt/hustlytasker
ENV_FILE="$ROOT/.env"
LOG="$ROOT/deploy.log"
REGISTRY=ghcr.io/lamphuoc-nguyen

log() { echo "$(date -u +%FT%TZ) $*" | tee -a "$LOG" >&2 || true; }  # || true: SSH đã đứt thì stderr hỏng, vẫn phải ghi log và chạy tiếp
die() { log "FAIL: $*"; exit 1; }

read -r svc tag extra <<< "${SSH_ORIGINAL_COMMAND:-$*}" || true
[ -z "${extra:-}" ] || die "usage: deploy.sh <api|web> <tag>"
case "${svc:-}" in
  api) var=API_IMAGE; timeout=600 ;;  # Flyway chạy lúc boot — bản có migration nặng cần lâu hơn ~60 s thường lệ
  web) var=WEB_IMAGE; timeout=120 ;;
  *) die "service must be api or web, got '${svc:-}'" ;;
esac
[[ "${tag:-}" =~ ^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$ ]] || die "bad tag '${tag:-}'"
image="$REGISTRY/hustlytasker-$svc:$tag"
container="hustlytasker-$svc-1"

IFS= read -r actor || actor=""
IFS= read -r token || token=""

cd "$ROOT"
exec 9>"$ROOT/sync/.lock"
flock -w 900 9 || die "neon-sync or another deploy still holds the lock after 15 min"

cfg=$(mktemp -d)
trap 'rm -rf "$cfg"' EXIT
if [ -n "$token" ]; then
  printf %s "$token" | DOCKER_CONFIG="$cfg" docker login ghcr.io -u "${actor:-github-actions}" --password-stdin >/dev/null \
    || die "ghcr login failed"
fi
unset token
if ! DOCKER_CONFIG="$cfg" docker pull -q "$image" >/dev/null; then
  docker image inspect "$image" >/dev/null 2>&1 || die "cannot pull $image and it is not on this host"
  log "pull failed, using local copy of $image"
fi

prev=$(grep -E "^$var=" "$ENV_FILE" | tail -1 | cut -d= -f2-)
[ -n "$prev" ] || die "no $var= line in .env"

set_image() {  # ghi vào file .env đang có (giữ owner + quyền 600), không thay inode
  local tmp; tmp=$(mktemp)
  awk -v k="$var" -v v="$1" -F= 'BEGIN{OFS="="} $1==k{print k, v; next} {print}' "$ENV_FILE" > "$tmp"
  cat "$tmp" > "$ENV_FILE"; rm -f "$tmp"
}

wait_healthy() {  # 0 = healthy, 1 = unhealthy / chết / quá giờ
  local deadline=$((SECONDS + timeout)) st
  while [ $SECONDS -lt $deadline ]; do
    st=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container" 2>/dev/null || echo missing)
    case "$st" in
      healthy) return 0 ;;
      unhealthy|exited|dead|missing) return 1 ;;
    esac
    sleep 5
  done
  return 1
}

log "deploy $svc: $prev -> $image"
set_image "$image"
# --no-deps: đổi .env làm hash cấu hình của api đổi theo (env_file), thiếu cờ này deploy web cũng tạo lại api (502 ~1 phút).
docker compose up -d --no-deps "$svc" >/dev/null 2>&1

if wait_healthy; then
  log "OK $svc $image"
  # Giữ bản đang chạy + bản trước + 3 bản gần nhất để rollback tay; còn lại xoá cho khỏi đầy đĩa.
  docker images "$REGISTRY/hustlytasker-$svc" --format '{{.Repository}}:{{.Tag}}' \
    | grep -vxF -e "$image" -e "$prev" | tail -n +4 | xargs -r docker rmi >/dev/null 2>&1 || true
  exit 0
fi

log "$svc failed its health check on $image (limit ${timeout}s) — last log lines:"
docker logs --tail 30 "$container" 2>&1 | tee -a "$LOG" >&2 || true
set_image "$prev"
docker compose up -d --no-deps "$svc" >/dev/null 2>&1
if wait_healthy; then
  die "rolled back to $prev (healthy)"
fi
die "rollback to $prev is NOT healthy either — check the VPS by hand"
