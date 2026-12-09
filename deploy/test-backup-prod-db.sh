#!/bin/bash
set -euo pipefail
umask 077
script_root=$(cd -- "$(dirname -- "$0")" && pwd -P)
repo_root=$(cd -- "$script_root/.." && pwd -P)
mkdir -p "$repo_root/build/verification"
bash -n "$repo_root/deploy/backup-prod-db.sh"
bash -n "$repo_root/deploy/mysql-prod-entrypoint.sh"
test_root=$(mktemp -d "$repo_root/build/verification/backup-shell-XXXXXX")
mkdir "$test_root/bin"
cat > "$test_root/bin/docker" <<'MOCK'
#!/bin/bash
if [ "$1" = inspect ]; then
  if [ "${MOCK_MODE:-}" = identity ]; then
    printf '%s\n' 'wrong-project|mysql|true'
  else
    printf '%s\n' 'aegis-triage-prod-infra|mysql|true'
  fi
else
  printf '%s\n' "$*" > "$MOCK_TRACE"
  if [ "${MOCK_MODE:-}" = empty ]; then exit 0; fi
  printf '%s\n' '-- synthetic SQL dump'
  if [ "${MOCK_MODE:-}" = dump-failure ]; then exit 27; fi
  if [ "${MOCK_MODE:-}" = interrupt ]; then kill -TERM "$PPID"; exit 0; fi
fi
MOCK
cat > "$test_root/bin/ln" <<'MOCK'
#!/bin/bash
if [ "${MOCK_MODE:-}" = collision ]; then
  destination=${!#}
  printf '%s\n' 'existing sentinel' > "$destination"
fi
/bin/ln "$@"
MOCK
chmod 0700 "$test_root/bin/docker"
chmod 0700 "$test_root/bin/ln"
export PATH="$test_root/bin:$PATH"
file_mode() {
  if [ "$(uname -s)" = Darwin ]; then stat -f %Lp "$1"; else stat -c %a "$1"; fi
}
run_case() {
  local name=$1 mode=$2 expect=$3
  local case_home="$test_root/$name home 한글"
  mkdir "$case_home"
  local code=0
  HOME="$case_home" MOCK_MODE="$mode" MOCK_TRACE="$case_home/trace" bash "$repo_root/deploy/backup-prod-db.sh" > "$case_home/output" 2> "$case_home/error" || code=$?
  if [ "$expect" = success ]; then
    if [ "$code" != 0 ]; then cat "$case_home/error" >&2; fi
    test "$code" = 0
    local files=("$case_home/aegis-triage-backups/production/"*.sql)
    test "${#files[@]}" = 1
    test -s "${files[0]}"
    test "$(file_mode "${files[0]}")" = 600
    test "$(file_mode "$case_home/aegis-triage-backups/production")" = 700
    grep -q -- '--ssl-mode=VERIFY_IDENTITY' "$case_home/trace"
    grep -q -- '--user=aegis_prod_backup' "$case_home/trace"
    grep -q -- '--single-transaction' "$case_home/trace"
  else
    test "$code" != 0
    if [ "$mode" = collision ]; then
      local files=("$case_home/aegis-triage-backups/production/"*.sql)
      test "${#files[@]}" = 1
      test "$(cat "${files[0]}")" = 'existing sentinel'
      test -z "$(find "$case_home/aegis-triage-backups/production" -name '.aegis-prod-*' -print)"
    else
      test -z "$(find "$case_home/aegis-triage-backups/production" -type f -print)"
    fi
  fi
  printf 'PASS %s exit=%s\n' "$name" "$code"
}
run_case success normal success
run_case failure dump-failure fail
run_case identity identity fail
run_case empty empty fail
run_case interrupt interrupt fail
run_case collision collision fail
link_home="$test_root/symlink home"
mkdir "$link_home" "$test_root/unrelated"
ln -s "$test_root/unrelated" "$link_home/aegis-triage-backups"
code=0
HOME="$link_home" MOCK_TRACE="$link_home/trace" bash "$repo_root/deploy/backup-prod-db.sh" > "$link_home/output" 2> "$link_home/error" || code=$?
test "$code" != 0
test -z "$(find "$test_root/unrelated" -type f -print)"
printf 'PASS symlink-refusal exit=%s\n' "$code"
code=0
HOME="$test_root" bash "$repo_root/deploy/backup-prod-db.sh" unexpected > "$test_root/usage-output" 2> "$test_root/usage-error" || code=$?
test "$code" != 0
printf 'PASS unexpected-argument exit=%s\n' "$code"
cat > "$test_root/bin/id" <<'MOCK'
#!/bin/bash
printf '1001\n'
MOCK
chmod 0700 "$test_root/bin/id"
code=0
bash "$repo_root/deploy/mysql-prod-entrypoint.sh" mysqld > "$test_root/nonroot-output" 2> "$test_root/nonroot-error" || code=$?
test "$code" != 0
grep -q 'root entrypoint' "$test_root/nonroot-error"
printf 'PASS wrapper-nonroot-refusal exit=%s\n' "$code"
printf 'PASS syntax backup+entrypoint\n'
stream_home="$test_root/stream home 한글"
mkdir "$stream_home" "$stream_home/.app-deploy.lock"
HOME="$stream_home" MOCK_TRACE="$stream_home/trace" bash "$repo_root/deploy/backup-prod-db.sh" --stdout > "$stream_home/output"
test "$(cat "$stream_home/output")" = '-- synthetic SQL dump'
test ! -e "$stream_home/aegis-triage-backups"
printf 'PASS stdout-no-plaintext-or-lock-regression\n'
