#!/usr/bin/env bash
set -euo pipefail
umask 077

# 검증된 이미지/JAR와 명시한 알림 모드를 같은 앱 잠금 아래 적용
[[ $# -eq 3 || $# -eq 4 ]] || { echo 'Usage: deploy-slack.sh DEPLOY_ROOT IMAGE_ID VERIFIED_JAR_SHA256 [ai|fallback|bind|issues]' >&2; exit 2; }
deploy_root=$1
image=$2
jar_sha=$3
mode=${4:-fallback}
[[ "$mode" = ai || "$mode" = fallback || "$mode" = bind || "$mode" = issues ]] || exit 2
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
  case "$1" in
    ai) printf '%s\n' compose.ai-alerts.yml;;
    fallback) printf '%s\n' compose.slack-alerts.yml;;
    bind) printf '%s\n' compose.github-bind.yml;;
    issues) printf '%s\n' compose.github-issues.yml;;
    *) return 1;;
  esac
}

compose_with() {
  local override=$1
  shift
  "$docker_bin" compose --project-name aegis-triage-app --env-file .env.app \
    -f compose.app.yml -f "$override" "$@"
}

expected_flags() {
  if [[ "$1" = fallback ]]; then
    printf '%s\n' AEGIS_AI_ENABLED=false AEGIS_AI_FALLBACK_ONLY=true AEGIS_NOTIFICATION_ENABLED=true \
      AEGIS_APPROVAL_ENABLED=false AEGIS_DECISION_ENABLED=false AEGIS_EXECUTION_ENABLED=false
  elif [[ "$1" = issues ]]; then
    printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=false AEGIS_NOTIFICATION_ENABLED=true \
      AEGIS_APPROVAL_ENABLED=true AEGIS_DECISION_ENABLED=true AEGIS_EXECUTION_ENABLED=true
  else
    printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=false AEGIS_NOTIFICATION_ENABLED=true \
      AEGIS_APPROVAL_ENABLED=true AEGIS_DECISION_ENABLED=false AEGIS_EXECUTION_ENABLED=false
  fi | LC_ALL=C sort
}

expected_public() {
  expected_flags "$1"
  if [[ "$1" = ai ]]; then
    printf '%s\n' AEGIS_AI_TARGETS=operator-review
  elif [[ "$1" = bind || "$1" = issues ]]; then
    printf '%s\n' AEGIS_AI_TARGETS=sadari-github-issues-v1 \
      AEGIS_EXECUTION_TARGET_REF=sadari-github-issues-v1 AEGIS_GITHUB_REPOSITORY=hwaiplay/sadari \
      AEGIS_GITHUB_REPOSITORY_ID=1169851604 AEGIS_EXECUTION_SOURCES=SADARI \
      AEGIS_EXECUTION_DAILY_LIMIT=1 AEGIS_DECISION_OPERATOR_ID=operator AEGIS_DECISION_SOURCES=SADARI
    [[ "$1" != issues ]] || printf '%s\n' AEGIS_GITHUB_TOKEN_PRESENT=true
  fi
}

active_mode() {
  local public legacy candidate
  public=$("$docker_bin" inspect --format '{{range .Config.Env}}{{$p:=split . "="}}{{$k:=index $p 0}}{{$n:=split $k "_"}}{{if and (ge (len $n) 2) (eq (index $n 0) "AEGIS") (or (eq (index $n 1) "EXECUTION") (eq (index $n 1) "GITHUB") (eq (index $n 1) "DECISION"))}}{{if not (or (eq $k "AEGIS_EXECUTION_ENABLED") (eq $k "AEGIS_EXECUTION_TARGET_REF") (eq $k "AEGIS_EXECUTION_SOURCES") (eq $k "AEGIS_EXECUTION_DAILY_LIMIT") (eq $k "AEGIS_GITHUB_REPOSITORY") (eq $k "AEGIS_GITHUB_REPOSITORY_ID") (eq $k "AEGIS_GITHUB_TOKEN") (eq $k "AEGIS_DECISION_ENABLED") (eq $k "AEGIS_DECISION_OPERATOR_ID") (eq $k "AEGIS_DECISION_SOURCES"))}}{{println "UNREVIEWED_OVERRIDE_PRESENT=true"}}{{end}}{{end}}{{if or (eq (index $p 0) "AEGIS_AI_ENABLED") (eq (index $p 0) "AEGIS_AI_FALLBACK_ONLY") (eq (index $p 0) "AEGIS_NOTIFICATION_ENABLED") (eq (index $p 0) "AEGIS_APPROVAL_ENABLED") (eq (index $p 0) "AEGIS_DECISION_ENABLED") (eq (index $p 0) "AEGIS_EXECUTION_ENABLED") (eq (index $p 0) "AEGIS_AI_TARGETS") (eq (index $p 0) "AEGIS_EXECUTION_TARGET_REF") (eq (index $p 0) "AEGIS_GITHUB_REPOSITORY") (eq (index $p 0) "AEGIS_GITHUB_REPOSITORY_ID") (eq (index $p 0) "AEGIS_EXECUTION_SOURCES") (eq (index $p 0) "AEGIS_EXECUTION_DAILY_LIMIT") (eq (index $p 0) "AEGIS_DECISION_OPERATOR_ID") (eq (index $p 0) "AEGIS_DECISION_SOURCES")}}{{println .}}{{end}}{{if or (eq (index $p 0) "AEGIS_EXECUTION_TOKEN") (eq (index $p 0) "SPRING_APPLICATION_JSON") (eq (index $p 0) "SPRING_CONFIG_IMPORT") (eq (index $p 0) "SPRING_CONFIG_LOCATION") (eq (index $p 0) "SPRING_CONFIG_ADDITIONAL_LOCATION") (eq (index $p 0) "JAVA_TOOL_OPTIONS") (eq (index $p 0) "JDK_JAVA_OPTIONS") (eq (index $p 0) "_JAVA_OPTIONS")}}{{println "UNREVIEWED_OVERRIDE_PRESENT=true"}}{{end}}{{if eq (index $p 0) "AEGIS_GITHUB_TOKEN"}}{{if eq . "AEGIS_GITHUB_TOKEN="}}{{println "AEGIS_GITHUB_TOKEN_PRESENT=false"}}{{else}}{{println "AEGIS_GITHUB_TOKEN_PRESENT=true"}}{{end}}{{end}}{{end}}' "$1" 2>/dev/null | sed '/^$/d' | LC_ALL=C sort) || return 1
  legacy=false
  if ! printf '%s\n' "$public" | grep -q '^AEGIS_EXECUTION_ENABLED='; then
    legacy=true
    public=$(printf '%s\n' "$public" AEGIS_EXECUTION_ENABLED=false | LC_ALL=C sort)
  fi
  for candidate in ai fallback bind issues; do
    if [[ "$legacy" = true && ( "$candidate" = bind || "$candidate" = issues ) ]]; then continue; fi
    if [[ "$public" = "$(expected_public "$candidate" | LC_ALL=C sort)" ]]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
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
    if guard_image "$previous" \
      && cp -p "$backup/.env.app" .env.app \
\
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

# 실제 검증한 guard-aware JAR만 허용합니다. 파일이 없으면 기존 배포 계약을 유지합니다.
guard_hash() {
  local sha=$1 floor=secrets/retention-guard-jars.txt
  [[ -e "$floor" || -L "$floor" ]] || return 0
  [[ -f "$floor" && ! -L "$floor" && -s "$floor" ]] || return 1
  [[ $(permission "$floor") = 600 && $(owner "$floor") = "$(id -u)" ]] || return 1
  [[ $(wc -c < "$floor") -le 6500 ]] || return 1
  if LC_ALL=C grep -Eqv '^[a-f0-9]{64}$' "$floor"; then return 1; fi
  LC_ALL=C grep -Fxq "$sha" "$floor"
}

guard_image() {
  local hash
  [[ -e secrets/retention-guard-jars.txt || -L secrets/retention-guard-jars.txt ]] || return 0
  hash=$("$docker_bin" run --rm --network none --read-only --cap-drop ALL \
    --security-opt no-new-privileges --entrypoint sha256sum "$1" /app/app.jar 2>/dev/null) || return 1
  guard_hash "${hash%% *}"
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
  elif [[ "$1" = ai ]]; then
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
  else
    cmp -s "$file" <(github_override "$1")
  fi
}

github_override() {
  local execution=false
  [[ "$1" != issues ]] || execution=true
  cat <<'EOF'
services:
  app:
    env_file: !override
      - path: ./secrets/app-prod.env
        format: raw
      - path: ./secrets/ai-prod.env
        format: raw
EOF
  if [[ "$1" = issues ]]; then
    cat <<'EOF'
      - path: ./secrets/github-prod.env
        format: raw
EOF
  fi
  cat <<EOF
    environment:
      AEGIS_AI_ENABLED: "true"
      AEGIS_AI_FALLBACK_ONLY: "false"
      AEGIS_NOTIFICATION_ENABLED: "true"
      AEGIS_APPROVAL_ENABLED: "true"
      AEGIS_DECISION_ENABLED: "$execution"
      AEGIS_EXECUTION_ENABLED: "$execution"
      AEGIS_AI_PROVIDER: openai
      AEGIS_AI_MODEL: gpt-6-luna
      AEGIS_AI_TARGETS: sadari-github-issues-v1
      AEGIS_AI_INPUT_USD_PER_MILLION: "0.10"
      AEGIS_AI_OUTPUT_USD_PER_MILLION: "0.50"
      AEGIS_AI_MONTHLY_BUDGET_USD: "10"
      AEGIS_AI_DAILY_BUDGET_USD: "0.01"
      AEGIS_AI_DAILY_CALL_LIMIT: "10"
      AEGIS_EXECUTION_TARGET_REF: sadari-github-issues-v1
      AEGIS_GITHUB_REPOSITORY: hwaiplay/sadari
      AEGIS_GITHUB_REPOSITORY_ID: "1169851604"
      AEGIS_EXECUTION_SOURCES: SADARI
      AEGIS_EXECUTION_DAILY_LIMIT: "1"
      AEGIS_DECISION_OPERATOR_ID: operator
      AEGIS_DECISION_SOURCES: SADARI
EOF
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

check_github_secret() {
  [[ -f secrets/github-prod.env && ! -L secrets/github-prod.env \
    && $(permission secrets/github-prod.env) = 600 \
    && $(owner secrets/github-prod.env) = "$(id -u)" \
    && $(owner secrets) = "$(id -u)" ]] || return 1
  cmp -s secrets/github-prod.env <(LC_ALL=C tr -cd '\012\041-\176' < secrets/github-prod.env) || return 1
  LC_ALL=C awk '
    NR != 1 || $0 !~ /^AEGIS_GITHUB_TOKEN=github_pat_[A-Za-z0-9_]+$/ { invalid=1 }
    NR == 1 { value=substr($0,20); if (length(value)<31 || length(value)>512) invalid=1 }
    END { exit (invalid || NR != 1) }
  ' secrets/github-prod.env
}

[[ -f .env.app && ! -L .env.app && $(permission .env.app) = 600 ]] || exit 1
[[ -d secrets && ! -L secrets && $(permission secrets) = 700 ]] || exit 1
[[ -f secrets/app-prod.env && ! -L secrets/app-prod.env \
  && $(permission secrets/app-prod.env) = 600 ]] || exit 1
[[ -f compose.app.yml && ! -L compose.app.yml ]] || exit 1
[[ $(grep -c '^AEGIS_SLACK_WEBHOOK_URL=' secrets/app-prod.env) = 1 ]] \
  && grep -Eq '^AEGIS_SLACK_WEBHOOK_URL=https://hooks\.slack\.com/services/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+$' \
  secrets/app-prod.env || { echo 'Slack secret is missing or invalid.' >&2; exit 1; }
if grep -Eq '^(AEGIS_OPENAI_API_KEY|AEGIS_GITHUB_|AEGIS_EXECUTION_|AEGIS_DECISION_|SPRING_APPLICATION_JSON|SPRING_CONFIG_(IMPORT|LOCATION|ADDITIONAL_LOCATION)|JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS)' secrets/app-prod.env; then
  echo 'Keep provider secrets and execution settings out of the base private file.' >&2
  exit 1
fi

container=$("$docker_bin" compose --project-name aegis-triage-app --env-file .env.app \
  -f compose.app.yml ps -q app 2>/dev/null) || exit 1
[[ -n "$container" ]] || exit 1
previous_mode=$(active_mode "$container") || { echo 'A canonical healthy Slack deployment is required for rollback.' >&2; exit 1; }
if [[ "$previous_mode" != fallback && "$explicit_mode" = false ]]; then
  echo 'An explicit mode is required for an existing AI or GitHub deployment.' >&2
  exit 1
fi
check_override "$mode" && check_override "$previous_mode" || { echo 'The reviewed mode override is required.' >&2; exit 1; }
if [[ "$mode" != fallback || "$previous_mode" != fallback ]]; then
  check_ai_secret || { echo 'AI secret is missing, invalid, or not private.' >&2; exit 1; }
fi
if [[ "$mode" = issues || "$previous_mode" = issues ]]; then
  check_github_secret || { echo 'GitHub secret is missing, invalid, or not private.' >&2; exit 1; }
fi
previous=$("$docker_bin" inspect --format '{{.Image}}' "$container" 2>/dev/null) || exit 1
[[ "$previous" =~ ^sha256:[a-f0-9]{64}$ ]] || exit 1
healthy "$previous" "$previous_mode" "$(override_for "$previous_mode")" || exit 1

# 비밀을 주입하지 않는 이미지 내부 파일 검사
actual_sha=$("$docker_bin" run --rm --network none --read-only --cap-drop ALL \
  --security-opt no-new-privileges --entrypoint sha256sum "$image" /app/app.jar 2>/dev/null) || exit 1
[[ "${actual_sha%% *}" = "$jar_sha" ]] || { echo 'Verified JAR hash mismatch.' >&2; exit 1; }
guard_hash "$jar_sha" && guard_image "$previous" || { echo 'Retention guard JAR floor rejected deployment or rollback image.' >&2; exit 1; }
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

if [[ "$mode" = issues ]]; then
  echo 'GitHub issue deployment is healthy; only explicitly approved v2 actions may execute.'
elif [[ "$mode" = bind ]]; then
  echo 'GitHub proposal binding is healthy; decisions and external execution remain disabled.'
elif [[ "$mode" = ai ]]; then
  echo 'AI Slack deployment is healthy; approval drafts are enabled and decisions remain disabled.'
else
  echo 'Slack deployment is healthy; AI and actions remain disabled.'
fi
