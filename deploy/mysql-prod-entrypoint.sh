#!/bin/bash
set -euo pipefail
umask 077

# 파일형 secret의 호스트 UID/mode 대신 MySQL 전용 tmpfs 권한 적용
if [ "$(id -u)" != 0 ]; then
  echo 'TLS staging requires the official image root entrypoint.' >&2
  exit 1
fi
install -d -m 0700 -o mysql -g mysql /run/aegis-tls
install -m 0444 -o mysql -g mysql /run/secrets/ca.pem /run/aegis-tls/ca.pem
install -m 0444 -o mysql -g mysql /run/secrets/server-cert.pem /run/aegis-tls/server-cert.pem
install -m 0400 -o mysql -g mysql /run/secrets/server-key.pem /run/aegis-tls/server-key.pem
exec /usr/local/bin/docker-entrypoint.sh "$@"
