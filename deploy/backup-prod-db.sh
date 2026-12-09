#!/bin/bash
set -euo pipefail
umask 077

stream=false
if [ "$#" -eq 1 ] && [ "$1" = --stdout ]; then
  stream=true
elif [ "$#" -ne 0 ]; then
  echo 'Usage: bash deploy/backup-prod-db.sh [--stdout]' >&2
  exit 1
fi
if [ "$stream" = false ]; then
home_root=$(cd -- "$HOME" && pwd -P)
backup_base="$home_root/aegis-triage-backups"
backup_root="$backup_base/production"
for directory in "$backup_base" "$backup_root"; do
  if [ -L "$directory" ] || { [ -e "$directory" ] && { [ ! -d "$directory" ] || [ ! -O "$directory" ]; }; }; then
    echo 'Backup directory must be an owned directory without symlinks.' >&2
    exit 1
  fi
  mkdir -p -- "$directory"
  chmod 0700 "$directory"
done
if [ "$(cd -- "$backup_root" && pwd -P)" != "$backup_root" ]; then
  echo 'Backup directory resolved outside the dedicated root.' >&2
  exit 1
fi
fi

container=aegis-triage-mysql-prod
identity=$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project" }}|{{ index .Config.Labels "com.docker.compose.service" }}|{{ .State.Running }}' "$container")
if [ "$identity" != 'aegis-triage-prod-infra|mysql|true' ]; then
  echo 'The dedicated production MySQL container is not running.' >&2
  exit 1
fi

dump() {
# shortcut: V1~V8 기본 테이블만 백업, view/trigger/routine/event 도입 전 백업·권한·복원 계약 변경
docker exec "$container" mysqldump \
  --defaults-extra-file=/run/secrets/mysql-backup-client.cnf \
  --host=127.0.0.1 --protocol=TCP --user=aegis_prod_backup \
  --ssl-mode=VERIFY_IDENTITY --ssl-ca=/run/aegis-tls/ca.pem \
  --single-transaction --quick --no-tablespaces --set-gtid-purged=OFF \
  --skip-triggers --skip-lock-tables --skip-routines --skip-events \
  --default-character-set=utf8mb4 --hex-blob aegis_triage_prod
}
if [ "$stream" = true ]; then
  dump
  exit
fi
partial=$(mktemp "$backup_root/.aegis-prod-XXXXXX")
trap 'rm -f -- "$partial"' EXIT
trap 'exit 1' HUP INT TERM
dump > "$partial"
if [ ! -s "$partial" ]; then
  echo 'MySQL returned an empty backup.' >&2
  exit 1
fi
backup_file="$backup_root/aegis_triage_prod-$(date -u +%Y%m%dT%H%M%SZ)-$$.sql"
if [ -e "$backup_file" ] || [ -L "$backup_file" ]; then
  echo 'Backup destination already exists.' >&2
  exit 1
fi
# 완성된 dump만 원자 공개하며 기존 파일 덮어쓰기 금지
ln -- "$partial" "$backup_file"
printf 'Backup created: %s\n' "$backup_file"
