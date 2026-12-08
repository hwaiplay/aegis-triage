#!/usr/bin/env bash
set -euo pipefail
umask 077

# 검증된 이미지/JAR 조합과 운영 Slack 모드를 함께 적용하는 앱 전용 진입점
[[ $# -eq 3 ]] || { echo 'Usage: deploy-slack.sh DEPLOY_ROOT IMAGE_ID VERIFIED_JAR_SHA256' >&2; exit 2; }
deploy_root=$1
image=$2
jar_sha=$3
docker_bin=${DOCKER_BIN:-docker}
[[ "$deploy_root" = /*/aegis-triage && ! -L "$deploy_root" ]] || exit 2
[[ "$image" =~ ^sha256:[a-f0-9]{64}$ && "$jar_sha" =~ ^[a-f0-9]{64}$ ]] || exit 2
cd -- "$deploy_root"
[[ "$PWD" = "$(pwd -P)" ]] || exit 2
lock="$PWD/.app-deploy.lock"
mkdir "$lock" 2>/dev/null || { echo 'Deployment locked; inspect the current deployment before retrying.' >&2; exit 1; }
backup=
changed=false
previous=

compose() {
  "$docker_bin" compose --project-name aegis-triage-app --env-file .env.app \
    -f compose.app.yml -f compose.slack-alerts.yml "$@"
}

active_flags() {
  "$docker_bin" inspect --format '{{range .Config.Env}}{{if or (eq . "AEGIS_AI_ENABLED=false") (eq . "AEGIS_AI_FALLBACK_ONLY=true") (eq . "AEGIS_NOTIFICATION_ENABLED=true") (eq . "AEGIS_APPROVAL_ENABLED=false") (eq . "AEGIS_DECISION_ENABLED=false")}}ok{{println}}{{end}}{{end}}' "$1" \
    2>/dev/null | grep -c '^ok$'
}

healthy() {
  local container
  container=$(compose ps -q app 2>/dev/null) || return 1
  [[ -n "$container" ]] || return 1
  [[ $("$docker_bin" inspect --format '{{.Image}}' "$container" 2>/dev/null) = "$1" ]] || return 1
  [[ $(active_flags "$container") = 5 ]] || return 1
  compose exec -T app /app/healthcheck.sh >/dev/null 2>&1
}

finish() {
  local result=$?
  trap - EXIT INT TERM
  if [[ "$result" -ne 0 && "$changed" = true ]]; then
    echo 'Deployment failed; restoring the previous Slack configuration and image.' >&2
    if cp -p "$backup/.env.app" .env.app \
      && AEGIS_APP_IMAGE="$previous" compose up -d --no-deps --no-build --pull never \
        --wait --wait-timeout 120 app >/dev/null 2>&1 \
      && healthy "$previous"; then
      echo 'Previous Slack deployment restored.' >&2
    else
      echo 'ROLLBACK FAILED: inspect the app and the private deployment backup.' >&2
    fi
  fi
  rmdir "$lock" 2>/dev/null || true
  exit "$result"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

permission() {
  if [[ $(uname -s) = Darwin ]]; then stat -f '%Lp' "$1"; else stat -c '%a' "$1"; fi
}

[[ -f .env.app && ! -L .env.app && $(permission .env.app) = 600 ]] || exit 1
[[ -d secrets && ! -L secrets && $(permission secrets) = 700 ]] || exit 1
[[ -f secrets/app-prod.env && ! -L secrets/app-prod.env \
  && $(permission secrets/app-prod.env) = 600 ]] || exit 1
[[ -f compose.app.yml && -f compose.slack-alerts.yml ]] || exit 1
cmp -s compose.slack-alerts.yml <(cat <<'EOF'
services:
  app:
    environment:
      AEGIS_AI_ENABLED: "false"
      AEGIS_AI_FALLBACK_ONLY: "true"
      AEGIS_NOTIFICATION_ENABLED: "true"
      AEGIS_APPROVAL_ENABLED: "false"
      AEGIS_DECISION_ENABLED: "false"
EOF
) || { echo 'The reviewed Slack override is required.' >&2; exit 1; }
[[ $(grep -c '^AEGIS_SLACK_WEBHOOK_URL=' secrets/app-prod.env) = 1 ]] \
  && grep -Eq '^AEGIS_SLACK_WEBHOOK_URL=https://hooks\.slack\.com/services/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+$' \
  secrets/app-prod.env || { echo 'Slack secret is missing or invalid.' >&2; exit 1; }

# 비밀을 주입하지 않는 이미지 내부 파일 검사와 기존 정상 배포 확인
actual_sha=$("$docker_bin" run --rm --network none --read-only --cap-drop ALL \
  --security-opt no-new-privileges --entrypoint sha256sum "$image" /app/app.jar 2>/dev/null) || exit 1
[[ "${actual_sha%% *}" = "$jar_sha" ]] || { echo 'Verified JAR hash mismatch.' >&2; exit 1; }
container=$(compose ps -q app 2>/dev/null) || exit 1
[[ -n "$container" && $(active_flags "$container") = 5 ]] || { echo 'A healthy Slack deployment is required for rollback.' >&2; exit 1; }
previous=$("$docker_bin" inspect --format '{{.Image}}' "$container" 2>/dev/null) || exit 1
[[ "$previous" =~ ^sha256:[a-f0-9]{64}$ ]] || exit 1
healthy "$previous" || exit 1
AEGIS_APP_IMAGE="$image" compose config --quiet >/dev/null 2>&1 || { echo 'Compose validation failed.' >&2; exit 1; }

[[ ! -L secrets/deployment-backups ]] || exit 1
install -d -m 700 secrets/deployment-backups
backup=$(mktemp -d "$PWD/secrets/deployment-backups/slack.XXXXXX")
cp -p .env.app "$backup/.env.app"
printf '%s\n' "$previous" > "$backup/image-id"
changed=true
awk -v image="$image" '!/^AEGIS_APP_IMAGE=/{print} END {print "AEGIS_APP_IMAGE=" image}' \
  "$backup/.env.app" > .env.app
if ! AEGIS_APP_IMAGE="$image" compose up -d --no-deps --no-build --pull never \
  --wait --wait-timeout 120 app >/dev/null 2>&1; then
  echo 'App startup failed.' >&2
  exit 1
fi
healthy "$image" || { echo 'App verification failed.' >&2; exit 1; }
changed=false
echo 'Slack deployment is healthy; AI and actions remain disabled.'
