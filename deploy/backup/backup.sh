#!/usr/bin/env bash
# Nightly Postgres backup for the VPS stack (staging or prod) — VPS_MONITORING_CHECKLIST Giai doan G, runbook
# deploy/PREPARATION_RUNBOOK.md §4.
#
#   pg_dump -Fc inside the `db` container  ->  age (public key only: the VPS can encrypt, never decrypt)
#   ->  /var/backups/hustlytasker (last KEEP_LOCAL files)  ->  Cloudflare R2 via rclone  ->  ping Healthchecks.io
#
# The plaintext dump never touches disk: pg_dump streams straight into age. A failure anywhere (pipefail) pings /fail,
# so a backup that silently stops is an alert, not a surprise on restore day.
#
# Config: /etc/hustlytasker/backup.env (chmod 600), see backup.env.example. Cron (root), 19:30 UTC = 02:30 VN:
#   30 19 * * * /opt/hustlytasker/deploy/backup/backup.sh >> /var/log/hustlytasker-backup.log 2>&1
set -euo pipefail

CONFIG="${1:-/etc/hustlytasker/backup.env}"
# shellcheck disable=SC1090
. "$CONFIG"
: "${COMPOSE_DIR:?set COMPOSE_DIR in $CONFIG}"
: "${COMPOSE_FILE:?set COMPOSE_FILE in $CONFIG}"
: "${AGE_RECIPIENT:?set AGE_RECIPIENT (age public key) in $CONFIG}"
: "${RCLONE_DEST:?set RCLONE_DEST (e.g. r2-backup:hustly-db-backups/daily) in $CONFIG}"
ENV_FILE="${ENV_FILE:-}"
LOCAL_DIR="${LOCAL_DIR:-/var/backups/hustlytasker}"
KEEP_LOCAL="${KEEP_LOCAL:-7}"
HC_URL="${HC_URL:-}"

ping_hc() {
    if [ -n "$HC_URL" ]; then curl -fsS -m 10 --retry 3 "${HC_URL}$1" >/dev/null || true; fi
}
trap 'echo "$(date -u +%FT%TZ) backup FAILED (line $LINENO)"; ping_hc /fail' ERR

ping_hc /start
umask 077
mkdir -p "$LOCAL_DIR"
STAMP="$(date -u +%Y%m%d-%H%M)"
OUT="$LOCAL_DIR/hustlytasker-$STAMP.dump.age"

compose=(docker compose -f "$COMPOSE_FILE")
if [ -n "$ENV_FILE" ]; then compose=(docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE"); fi

cd "$COMPOSE_DIR"
# $POSTGRES_USER / $POSTGRES_DB are expanded INSIDE the db container (single quotes), from its own environment.
"${compose[@]}" exec -T db sh -c 'pg_dump -Fc -U "$POSTGRES_USER" "$POSTGRES_DB"' \
    | age -r "$AGE_RECIPIENT" -o "$OUT.part"
# pg_dump errors are caught by pipefail; this catches the other failure: an (almost) empty stream. The age header alone
# is ~200 bytes, and even the bare schema of this app dumps to far more than 2 KB.
if [ "$(stat -c %s "$OUT.part")" -lt 2048 ]; then
    echo "$(date -u +%FT%TZ) backup too small: $(stat -c %s "$OUT.part") bytes"
    false
fi
mv "$OUT.part" "$OUT"

# --no-check-dest: copy without listing the bucket first (the token only needs object read/write on this one bucket).
rclone copyto "$OUT" "$RCLONE_DEST/$(basename "$OUT")" --s3-no-check-bucket --no-check-dest

# Keep only the newest KEEP_LOCAL files on the VPS (R2 keeps 90 days through its lifecycle rule).
ls -1t "$LOCAL_DIR"/hustlytasker-*.dump.age | tail -n +"$((KEEP_LOCAL + 1))" | xargs -r rm -f --

echo "$(date -u +%FT%TZ) backup ok: $(basename "$OUT") $(stat -c %s "$OUT") bytes"
ping_hc ""
