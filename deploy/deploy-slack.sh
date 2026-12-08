#!/usr/bin/env bash
set -euo pipefail
umask 077

# 검증된 이미지/JAR와 명시한 알림 모드를 같은 앱 잠금 아래 적용
[[ $# -eq 3 || $# -eq 4 ]] || { echo 'Usage: deploy-slack.sh DEPLOY_ROOT IMAGE_ID VERIFIED_JAR_SHA256 [ai|fallback]' >&2; exit 2; }
deploy_root=$1
image=$2
jar_sha=$3
mode=${4:-fallback}
[[ "$mode" = ai || "$mode" = fallback ]] || exit 2
explicit_mode=false
[[ $# -ne 4 ]] || explicit_mode=true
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
previous_mode=

override_for() {
  if [[ "$1" = ai ]]; then printf '%s\n' compose.ai-alerts.yml; else printf '%s\n' compose.slack-alerts.yml; fi
}

compose_with() {
  local override=$1
  shift
  "$docker_bin" compose --project-name aegis-triage-app --env-file .env.app \
    -f compose.app.yml -f "$override" "$@"
}

expected_flags() {
  if [[ "$1" = ai ]]; then
    printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=false AEGIS_NOTIFICATION_ENABLED=true \
      AEGIS_APPROVAL_ENABLED=true AEGIS_DECISION_ENABLED=false
  else
    printf '%s\n' AEGIS_AI_ENABLED=false AEGIS_AI_FALLBACK_ONLY=true AEGIS_NOTIFICATION_ENABLED=true \
      AEGIS_APPROVAL_ENABLED=false AEGIS_DECISION_ENABLED=false
  fi | LC_ALL=C sort
}

active_mode() {
  local flags
  flags=$("$docker_bin" inspect --format '{{range .Config.Env}}{{$p:=split . "="}}{{if or (eq (index $p 0) "AEGIS_AI_ENABLED") (eq (index $p 0) "AEGIS_AI_FALLBACK_ONLY") (eq (index $p 0) "AEGIS_NOTIFICATION_ENABLED") (eq (index $p 0) "AEGIS_APPROVAL_ENABLED") (eq (index $p 0) "AEGIS_DECISION_ENABLED")}}{{println .}}{{end}}{{end}}' "$1" 2>/dev/null | sed '/^$/d' | LC_ALL=C sort) || return 1
  if [[ "$flags" = "$(expected_flags ai)" ]]; then printf '%s\n' ai
  elif [[ "$flags" = "$(expected_flags fallback)" ]]; then printf '%s\n' fallback
  else return 1
  fi
}

healthy() {
  local container
  container=$(compose_with "$3" ps -q app 2>/dev/null) || return 1
  [[ -n "$container" ]] || return 1
  [[ $("$docker_bin" inspect --format '{{.Image}}' "$container" 2>/dev/null) = "$1" ]] || return 1
  [[ $(active_mode "$container") = "$2" ]] || return 1
  compose_with "$3" exec -T app /app/healthcheck.sh >/dev/null 2>&1
}

finish() {
  local result=$?
  trap - EXIT INT TERM
  if [[ "$result" -ne 0 && "$changed" = true ]]; then
    echo 'Deployment failed; restoring the previous Slack configuration and image.' >&2
    if cp -p "$backup/.env.app" .env.app \
      && AEGIS_APP_IMAGE="$previous" compose_with "$backup/compose.previous.yml" up -d --no-deps --no-build --pull never \
        --wait --wait-timeout 120 app >/dev/null 2>&1 \
      && healthy "$previous" "$previous_mode" "$backup/compose.previous.yml"; then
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

owner() {
  if [[ $(uname -s) = Darwin ]]; then stat -f '%u' "$1"; else stat -c '%u' "$1"; fi
}

check_override() {
  local file
  file=$(override_for "$1")
  [[ -f "$file" && ! -L "$file" ]] || return 1
  if [[ "$1" = fallback ]]; then
    cmp -s "$file" <(cat <<'EOF'
services:
  app:
    environment:
      AEGIS_AI_ENABLED: "false"
      AEGIS_AI_FALLBACK_ONLY: "true"
      AEGIS_NOTIFICATION_ENABLED: "true"
      AEGIS_APPROVAL_ENABLED: "false"
      AEGIS_DECISION_ENABLED: "false"
EOF
)
  else
    cmp -s "$file" <(cat <<'EOF'
services:
  app:
    env_file: !override
      - path: ./secrets/app-prod.env
        format: raw
      - path: ./secrets/ai-prod.env
        format: raw
    environment:
      AEGIS_AI_ENABLED: "true"
      AEGIS_AI_FALLBACK_ONLY: "false"
      AEGIS_NOTIFICATION_ENABLED: "true"
      AEGIS_APPROVAL_ENABLED: "true"
      AEGIS_DECISION_ENABLED: "false"
      AEGIS_AI_PROVIDER: openai
      AEGIS_AI_MODEL: gpt-6-luna
      AEGIS_AI_TARGETS: operator-review
      AEGIS_AI_INPUT_USD_PER_MILLION: "0.10"
      AEGIS_AI_OUTPUT_USD_PER_MILLION: "0.50"
      AEGIS_AI_MONTHLY_BUDGET_USD: "10"
      AEGIS_AI_DAILY_BUDGET_USD: "0.01"
      AEGIS_AI_DAILY_CALL_LIMIT: "10"
EOF
)
  fi
}

check_ai_secret() {
  [[ -f secrets/ai-prod.env && ! -L secrets/ai-prod.env \
    && $(permission secrets/ai-prod.env) = 600 \
    && $(owner secrets/ai-prod.env) = "$(id -u)" \
    && $(owner secrets) = "$(id -u)" ]] || return 1
  # 일부 awk의 NUL 무시를 방지하는 실제 바이트 대조
  cmp -s secrets/ai-prod.env <(LC_ALL=C tr -cd '\012\041-\176' < secrets/ai-prod.env) || return 1
  LC_ALL=C awk '
    NR != 1 || $0 !~ /^AEGIS_OPENAI_API_KEY=[!-~]+$/ { invalid=1 }
    NR == 1 { value=substr($0,22); if (length(value)<1 || length(value)>512) invalid=1 }
    END { exit (invalid || NR != 1) }
  ' secrets/ai-prod.env
}

[[ -f .env.app && ! -L .env.app && $(permission .env.app) = 600 ]] || exit 1
[[ -d secrets && ! -L secrets && $(permission secrets) = 700 ]] || exit 1
[[ -f secrets/app-prod.env && ! -L secrets/app-prod.env \
  && $(permission secrets/app-prod.env) = 600 ]] || exit 1
[[ -f compose.app.yml && ! -L compose.app.yml ]] || exit 1
[[ $(grep -c '^AEGIS_SLACK_WEBHOOK_URL=' secrets/app-prod.env) = 1 ]] \
  && grep -Eq '^AEGIS_SLACK_WEBHOOK_URL=https://hooks\.slack\.com/services/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+$' \
  secrets/app-prod.env || { echo 'Slack secret is missing or invalid.' >&2; exit 1; }
if grep -q '^AEGIS_OPENAI_API_KEY=' secrets/app-prod.env; then
  echo 'Keep the AI key in its dedicated private file.' >&2
  exit 1
fi

container=$("$docker_bin" compose --project-name aegis-triage-app --env-file .env.app \
  -f compose.app.yml ps -q app 2>/dev/null) || exit 1
[[ -n "$container" ]] || exit 1
previous_mode=$(active_mode "$container") || { echo 'A canonical healthy Slack deployment is required for rollback.' >&2; exit 1; }
if [[ "$previous_mode" = ai && "$explicit_mode" = false ]]; then
  echo 'An explicit ai or fallback mode is required for an existing AI deployment.' >&2
  exit 1
fi
check_override "$mode" && check_override "$previous_mode" || { echo 'The reviewed mode override is required.' >&2; exit 1; }
if [[ "$mode" = ai || "$previous_mode" = ai ]]; then
  check_ai_secret || { echo 'AI secret is missing, invalid, or not private.' >&2; exit 1; }
fi
previous=$("$docker_bin" inspect --format '{{.Image}}' "$container" 2>/dev/null) || exit 1
[[ "$previous" =~ ^sha256:[a-f0-9]{64}$ ]] || exit 1
healthy "$previous" "$previous_mode" "$(override_for "$previous_mode")" || exit 1

# 비밀을 주입하지 않는 이미지 내부 파일 검사
actual_sha=$("$docker_bin" run --rm --network none --read-only --cap-drop ALL \
  --security-opt no-new-privileges --entrypoint sha256sum "$image" /app/app.jar 2>/dev/null) || exit 1
[[ "${actual_sha%% *}" = "$jar_sha" ]] || { echo 'Verified JAR hash mismatch.' >&2; exit 1; }
override=$(override_for "$mode")
AEGIS_APP_IMAGE="$image" compose_with "$override" config --quiet >/dev/null 2>&1 || { echo 'Compose validation failed.' >&2; exit 1; }

[[ ! -L secrets/deployment-backups ]] || exit 1
install -d -m 700 secrets/deployment-backups
backup=$(mktemp -d "$PWD/secrets/deployment-backups/slack.XXXXXX")
cp -p .env.app "$backup/.env.app"
cp -p "$(override_for "$previous_mode")" "$backup/compose.previous.yml"
chmod 600 "$backup/compose.previous.yml"
printf '%s\n' "$previous" > "$backup/image-id"
printf '%s\n' "$previous_mode" > "$backup/mode"
changed=true
awk -v image="$image" '!/^AEGIS_APP_IMAGE=/{print} END {print "AEGIS_APP_IMAGE=" image}' \
  "$backup/.env.app" > .env.app
if ! AEGIS_APP_IMAGE="$image" compose_with "$override" up -d --no-deps --no-build --pull never \
  --wait --wait-timeout 120 app >/dev/null 2>&1; then
  echo 'App startup failed.' >&2
  exit 1
fi
healthy "$image" "$mode" "$override" || { echo 'App verification failed.' >&2; exit 1; }
changed=false

if [[ "$mode" = ai ]]; then
  echo 'AI Slack deployment is healthy; approval drafts are enabled and decisions remain disabled.'
else
  echo 'Slack deployment is healthy; AI and actions remain disabled.'
fi
