"""배포 실패·중단 시 불변 이미지와 기존 설정을 보존하는 경계 검사."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

OLD = "sha256:" + "a" * 64
NEW = "sha256:" + "b" * 64
JAR = "c" * 64
AI_KEY = "sk-AI_SECRET_CANARY$RAW#KEEP\"'!"
GITHUB_KEY = "github_pat_SYNTHETIC_CANARY_TOKEN_FOR_TESTS_ONLY"
SCRIPT = Path(__file__).with_name("deploy-slack.sh").resolve()
BASH = os.environ.get("BASH_BIN", "bash")
MOCK = r'''#!/usr/bin/env bash
set -eu
if [[ $1 = run ]]; then
  [[ $MODE != incompatible ]] || exit 1
  hash=$JAR
  if [[ $MODE = floorold && " $* " = *" $OLD "* ]]; then hash=$(printf 'd%.0s' {1..64}); fi
  printf '%s  /app/app.jar\n' "$hash"
elif [[ $1 = inspect ]]; then
  case "$3" in
    *Config.Env*)
      case "$(cat "$STATE/mode")" in
        ai) printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=false AEGIS_NOTIFICATION_ENABLED=true AEGIS_APPROVAL_ENABLED=true AEGIS_DECISION_ENABLED=false AEGIS_AI_TARGETS=operator-review;;
        fallback) printf '%s\n' AEGIS_AI_ENABLED=false AEGIS_AI_FALLBACK_ONLY=true AEGIS_NOTIFICATION_ENABLED=true AEGIS_APPROVAL_ENABLED=false AEGIS_DECISION_ENABLED=false;;
        bind|issues)
          active=$(cat "$STATE/mode")
          flag=false; [[ $active != issues ]] || flag=true
          printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=false AEGIS_NOTIFICATION_ENABLED=true AEGIS_APPROVAL_ENABLED=true AEGIS_DECISION_ENABLED="$flag" AEGIS_EXECUTION_ENABLED="$flag" \
            AEGIS_AI_TARGETS=sadari-github-issues-v1 AEGIS_EXECUTION_TARGET_REF=sadari-github-issues-v1 \
            AEGIS_GITHUB_REPOSITORY=hwaiplay/sadari AEGIS_GITHUB_REPOSITORY_ID=1169851604 \
            AEGIS_EXECUTION_SOURCES=SADARI AEGIS_EXECUTION_DAILY_LIMIT=1 AEGIS_DECISION_OPERATOR_ID=operator AEGIS_DECISION_SOURCES=SADARI
          [[ $active != issues ]] || printf '%s\n' AEGIS_GITHUB_TOKEN_PRESENT=true;;
        *) printf '%s\n' AEGIS_AI_ENABLED=true AEGIS_AI_FALLBACK_ONLY=true AEGIS_NOTIFICATION_ENABLED=true AEGIS_APPROVAL_ENABLED=false AEGIS_DECISION_ENABLED=false;;
      esac
      case "$MODE" in
        hiddenexecution) printf '%s\n' AEGIS_EXECUTION_ENABLED=true;;
        duplicateexecution) printf '%s\n' AEGIS_EXECUTION_ENABLED=false AEGIS_EXECUTION_ENABLED=false;;
        driftbinding) printf '%s\n' AEGIS_GITHUB_REPOSITORY=unexpected/repository;;
        futureoverride) printf '%s\n' UNREVIEWED_OVERRIDE_PRESENT=true;;
        hiddenjvm) printf '%s\n' UNREVIEWED_OVERRIDE_PRESENT=true;;
        hiddenalias) printf '%s\n' UNREVIEWED_OVERRIDE_PRESENT=true;;
        hiddenkey) printf '%s\n' AEGIS_GITHUB_TOKEN_PRESENT=true;;
      esac
      # Docker CLI는 개행으로 끝난 template 출력 뒤에도 마지막 개행을 추가
      printf '\n';;
    *Image*) cat "$STATE/image";;
    *) exit 1;;
  esac
elif [[ $1 = compose ]]; then
  case " $* " in
    *' config '*) [[ $MODE != configfail ]];;
    *' ps '*) echo container;;
    *' exec '*) [[ $MODE != healthfail || $(cat "$STATE/image") = "$OLD" ]];;
    *' up '*)
      [[ " $* " = *' --no-deps '* && " $* " = *' --no-build '* && " $* " = *' --pull never '* ]] || exit 9
      count=$(cat "$STATE/count"); count=$((count+1)); echo "$count" > "$STATE/count"
      echo "$AEGIS_APP_IMAGE" > "$STATE/image"
      override=
      previous=
      for value in "$@"; do
        if [[ $previous = -f ]]; then override=$value; fi
        previous=$value
      done
      if grep -q 'AEGIS_EXECUTION_ENABLED: "true"' "$override"; then active=issues
      elif grep -q 'AEGIS_EXECUTION_TARGET_REF:' "$override"; then active=bind
      elif grep -q 'AEGIS_AI_ENABLED: "true"' "$override"; then active=ai; else active=fallback; fi
      echo "$active" > "$STATE/mode"
      echo "$active" >> "$STATE/up-modes"
      if [[ $count = 1 && $MODE = flagfail ]]; then echo invalid > "$STATE/mode"; fi
      if [[ $count = 1 && $MODE = upfail ]]; then exit 1; fi
      if [[ $count = 1 && $MODE = interrupted ]]; then kill -TERM "$PPID"; fi
      ;;
    *) exit 1;;
  esac
else exit 1
fi
'''


def write_lf(path, value):
    with path.open("w", encoding="utf-8", newline="\n") as output:
        output.write(value)


def shell_path(path):
    value = path.as_posix()
    return "/" + value[0].lower() + value[2:] if os.name == "nt" else value


class SlackDeploymentTests(unittest.TestCase):
    def run_case(self, mode, expected, changed=False, start="fallback", target=None):
        with tempfile.TemporaryDirectory(prefix="slack-deploy-test ") as temporary:
            parent = Path(temporary).resolve()
            root = parent / "aegis-triage"
            root.mkdir()
            (root / "secrets").mkdir()
            (root / "secrets/app-prod.env").write_text(
                "AEGIS_SLACK_WEBHOOK_URL=https://hooks.slack.com/services/fake/fake/SECRET_CANARY\n")
            original_secret = (root / "secrets/app-prod.env").read_bytes()
            ai_file = root / "secrets/ai-prod.env"
            write_lf(ai_file, "AEGIS_OPENAI_API_KEY=" + AI_KEY + "\n")
            github_file = root / "secrets/github-prod.env"
            write_lf(github_file, "AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + "\n")
            original = f"AEGIS_APP_IMAGE={OLD}\n"
            (root / ".env.app").write_text(original)
            (root / "compose.app.yml").write_text("services: {app: {}}\n")
            (root / "compose.slack-alerts.yml").write_bytes(
                SCRIPT.with_name("slack-alerts.compose.yml").read_bytes())
            (root / "compose.ai-alerts.yml").write_bytes(
                SCRIPT.with_name("ai-alerts.compose.yml").read_bytes())
            for item in ("bind", "issues"):
                (root / ("compose.github-" + item + ".yml")).write_bytes(
                    SCRIPT.with_name("github-" + item + ".compose.yml").read_bytes())
            if mode.startswith("floor"):
                floor = root / "secrets/retention-guard-jars.txt"
                write_lf(floor, ("d" * 64 if mode == "floortarget" else JAR) + "\n")
                if mode == "floorinvalid":
                    write_lf(floor, JAR + "\nnot-a-hash\n")
                floor.chmod(0o600)
            state = parent / "state"
            state.mkdir()
            (state / "image").write_text(OLD + "\n")
            (state / "count").write_text("0\n")
            (state / "mode").write_text(start + "\n")
            (state / "up-modes").write_text("")
            binaries = parent / "bin"
            binaries.mkdir()
            docker = binaries / "docker"
            write_lf(docker, MOCK)
            docker.chmod(0o755)
            # Windows Git Bash의 chmod는 Unix 권한을 변경하지 않아 권한 판정만 대역 처리
            if os.name == "nt":
                write_lf(binaries / "stat",
                    '#!/usr/bin/env bash\n'
                    'if [[ $* = *%u* ]]; then\n'
                    '  if [[ $MODE = aiowner && ${@: -1} = secrets/ai-prod.env || '
                    '$MODE = ghowner && ${@: -1} = secrets/github-prod.env ]]; then echo 999999; else id -u; fi\n'
                    'elif [[ $MODE = aipermission && ${@: -1} = secrets/ai-prod.env || '
                    '$MODE = ghpermission && ${@: -1} = secrets/github-prod.env ]]; then echo 644\n'
                    'elif [[ ${@: -1} = secrets ]]; then echo 700\n'
                    'else echo 600; fi\n')
                write_lf(binaries / "install",
                    '#!/usr/bin/env bash\nset -eu\nif [[ $1 = -d ]]; then mkdir -p "${@: -1}"; '
                    'else cp "${@: -2:1}" "${@: -1}"; fi\n')
            else:
                (root / "secrets").chmod(0o700)
                (root / ".env.app").chmod(0o600)
                (root / "secrets/app-prod.env").chmod(0o600)
                ai_file.chmod(0o600)
                github_file.chmod(0o600)
            if mode == "locked":
                (root / ".app-deploy.lock").mkdir()
            if mode == "wrongmode":
                file = root / "compose.slack-alerts.yml"
                file.write_text(file.read_text().replace('FALLBACK_ONLY: "true"', 'FALLBACK_ONLY: "false"'))
            if mode == "duplicatesecret":
                with (root / "secrets/app-prod.env").open("a") as file:
                    file.write("AEGIS_SLACK_WEBHOOK_URL=\n")
            if mode == "wrongai":
                file = root / "compose.ai-alerts.yml"
                write_lf(file, file.read_text().replace('MONTHLY_BUDGET_USD: "10"', 'MONTHLY_BUDGET_USD: "100"'))
            if mode == "aimissing":
                ai_file.unlink()
            if mode == "aiduplicate":
                write_lf(ai_file, ("AEGIS_OPENAI_API_KEY=" + AI_KEY + "\n") * 2)
            if mode == "aiextra":
                write_lf(ai_file, "AEGIS_OPENAI_API_KEY=" + AI_KEY + "\nAEGIS_AI_DAILY_CALL_LIMIT=1000\n")
            if mode == "aiinvalid":
                write_lf(ai_file, "AEGIS_OPENAI_API_KEY=bad key\n")
            if mode == "ainul":
                write_lf(ai_file, "AEGIS_OPENAI_API_KEY=" + AI_KEY + chr(0) + "\n")
            if mode == "aitoolong":
                write_lf(ai_file, "AEGIS_OPENAI_API_KEY=" + "x" * 513 + "\n")
            if mode == "aipermission" and os.name != "nt":
                ai_file.chmod(0o644)
            if mode == "aiowner" and os.name != "nt":
                # 소유자 교체는 관리자 권한이 필요하므로 Linux/Mac에서는 stat만 대역 처리
                write_lf(binaries / "stat", '#!/usr/bin/env bash\n'
                    'if [[ $* = *%u* && ${@: -1} = secrets/ai-prod.env ]]; then echo 999999; '
                    'else /usr/bin/stat "$@"; fi\n')
                (binaries / "stat").chmod(0o755)
            if mode == "aibasekey":
                with (root / "secrets/app-prod.env").open("a") as output:
                    output.write("AEGIS_OPENAI_API_KEY=" + AI_KEY + "\n")
                original_secret = (root / "secrets/app-prod.env").read_bytes()
            if mode == "ghmissing":
                github_file.unlink()
            if mode in ("ghduplicate", "ghextra", "ghinvalid", "ghnul", "ghspace", "ghcrlf", "ghtoolong"):
                values = {
                    "ghduplicate": ("AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + "\n") * 2,
                    "ghextra": "AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + "\nAEGIS_EXECUTION_DAILY_LIMIT=100\n",
                    "ghinvalid": "AEGIS_GITHUB_TOKEN=sk-wrong-provider\n",
                    "ghnul": "AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + chr(0) + "\n",
                    "ghspace": "AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + " \n",
                    "ghcrlf": "AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + "\r\n",
                    "ghtoolong": "AEGIS_GITHUB_TOKEN=github_pat_" + "x" * 502 + "\n",
                }
                write_lf(github_file, values[mode])
            if mode == "ghpermission" and os.name != "nt":
                github_file.chmod(0o644)
            if mode == "ghowner" and os.name != "nt":
                write_lf(binaries / "stat", '#!/usr/bin/env bash\n'
                    'if [[ $* = *%u* && ${@: -1} = secrets/github-prod.env ]]; then echo 999999; '
                    'else /usr/bin/stat "$@"; fi\n')
                (binaries / "stat").chmod(0o755)
            if mode == "ghbasekey":
                with (root / "secrets/app-prod.env").open("a") as output:
                    output.write("AEGIS_GITHUB_TOKEN=" + GITHUB_KEY + "\n")
            if mode in ("basesettings", "basealias", "basejvm"):
                with (root / "secrets/app-prod.env").open("a") as output:
                    output.write("AEGIS_EXECUTION_TOKEN=ALIAS_SECRET_CANARY\n" if mode == "basealias" else "_JAVA_OPTIONS=-Daegis.execution.enabled=true\n" if mode == "basejvm" else "AEGIS_EXECUTION_ENABLED=true\n")
            if mode in ("wrongbind", "wrongissues"):
                file = root / ("compose.github-" + mode[5:] + ".yml")
                write_lf(file, file.read_text().replace('DAILY_LIMIT: "1"', 'DAILY_LIMIT: "100"'))
            if mode in ("aisymlink", "ghsymlink"):
                link_file = ai_file if mode == "aisymlink" else github_file
                if os.name == "nt":
                    # Windows에서 symlink 권한이 없으면 Git Bash ln을 사용해 실제 링크 생성 여부 확인
                    result = subprocess.run([BASH, "-c", 'mv "$1" "$1.real"; ln -s "$1.real" "$1"; test -L "$1"',
                        "test", shell_path(link_file)], capture_output=True, timeout=10)
                    if result.returncode:
                        self.skipTest("Native symlink creation is unavailable")
                else:
                    link_file.rename(link_file.with_suffix(".real"))
                    link_file.symlink_to(link_file.with_suffix(".real"))
            original_secret = (root / "secrets/app-prod.env").read_bytes()
            ai_before = ai_file.read_bytes() if ai_file.exists() else None
            github_before = github_file.read_bytes() if github_file.exists() else None
            public_before = {path.name: path.read_bytes() for path in root.glob("compose.*.yml")}
            environment = dict(os.environ, PATH=str(binaries) + os.pathsep + os.environ.get("PATH", ""),
                               MOCK_BIN=shell_path(binaries), DOCKER_BIN=shell_path(docker),
                               STATE=shell_path(state), MODE=mode, JAR=JAR, OLD=OLD)
            arguments = [BASH, "-c", 'export PATH="$MOCK_BIN:$PATH"; script=$1; shift; source "$script"',
                         "test", shell_path(SCRIPT), shell_path(root), NEW, JAR]
            if target is not None:
                arguments.append(target)
            result = subprocess.run(arguments, env=environment,
                                    capture_output=True, text=True, encoding="utf-8", timeout=20)
            self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
            self.assertNotIn("SECRET_CANARY", result.stdout + result.stderr)
            self.assertNotIn(AI_KEY, result.stdout + result.stderr)
            self.assertNotIn(GITHUB_KEY, result.stdout + result.stderr)
            self.assertNotIn("ALIAS_SECRET_CANARY", result.stdout + result.stderr)
            self.assertEqual((state / "image").read_text().strip(), NEW if changed else OLD)
            if not changed:
                self.assertEqual((root / ".env.app").read_text(), original)
            self.assertEqual((root / ".app-deploy.lock").exists(), mode == "locked")
            self.assertEqual((root / "secrets/app-prod.env").read_bytes(), original_secret)
            self.assertEqual(ai_file.read_bytes() if ai_file.exists() else None, ai_before)
            self.assertEqual(github_file.read_bytes() if github_file.exists() else None, github_before)
            self.assertEqual({path.name: path.read_bytes() for path in root.glob("compose.*.yml")}, public_before)
            final_mode = (target or "fallback") if changed else start
            self.assertEqual((state / "mode").read_text().strip(), final_mode)
            up_modes = (state / "up-modes").read_text().splitlines()
            if up_modes:
                self.assertEqual(up_modes[0], target or "fallback")
                self.assertEqual(up_modes[-1], final_mode)
                backups = list((root / "secrets/deployment-backups").glob("slack.*"))
                self.assertEqual(len(backups), 1)
                self.assertEqual((backups[0] / "mode").read_text().strip(), start)
                self.assertEqual((backups[0] / "image-id").read_text().strip(), OLD)
            return int((state / "count").read_text())

    def test_retention_floor_accepts_reviewed_target_and_rollback(self):
        self.run_case("floorallow", 0, changed=True)

    def test_retention_floor_rejects_old_target_old_rollback_and_invalid_file(self):
        for mode in ("floortarget", "floorold", "floorinvalid"):
            with self.subTest(mode=mode):
                self.run_case(mode, 1)

    def test_success(self):
        self.assertEqual(self.run_case("success", 0, changed=True), 1)

    def test_preflight_failures_preserve_files(self):
        for mode in ("locked", "incompatible", "configfail", "wrongmode", "duplicatesecret"):
            with self.subTest(mode=mode):
                self.assertEqual(self.run_case(mode, 1), 0)

    def test_failed_start_or_health_restores_previous(self):
        for mode in ("upfail", "healthfail"):
            with self.subTest(mode=mode):
                self.assertEqual(self.run_case(mode, 1), 2)

    def test_interruption_restores_previous(self):
        self.assertEqual(self.run_case("interrupted", 143), 2)

    def test_explicit_mode_transitions_and_ai_redeploy(self):
        for start, target in (("fallback", "ai"), ("ai", "ai"), ("ai", "fallback")):
            with self.subTest(start=start, target=target):
                self.assertEqual(self.run_case("success", 0, changed=True, start=start, target=target), 1)

    def test_real_docker_template_trailing_newline_preserves_mode_detection(self):
        self.assertEqual(self.run_case("success", 0, changed=True, target="ai"), 1)

    def test_ai_requires_explicit_mode_and_canonical_current_flags(self):
        self.assertEqual(self.run_case("success", 1, start="ai"), 0)
        self.assertEqual(self.run_case("success", 1, start="invalid", target="ai"), 0)

    def test_ai_secret_and_override_fail_before_changes(self):
        for issue in ("aimissing", "aiduplicate", "aiextra", "aiinvalid", "ainul", "aitoolong",
                      "aipermission", "aiowner", "wrongai", "aibasekey", "aisymlink"):
            with self.subTest(issue=issue):
                self.assertEqual(self.run_case(issue, 1, target="ai"), 0)

    def test_ai_rollback_requires_previous_mode_secret(self):
        self.assertEqual(self.run_case("aimissing", 1, start="ai", target="fallback"), 0)

    def test_mode_transitions_restore_original_mode_and_image(self):
        for start, target in (("fallback", "ai"), ("ai", "ai"), ("ai", "fallback")):
            for issue, code in (("upfail", 1), ("healthfail", 1), ("flagfail", 1), ("interrupted", 143)):
                with self.subTest(start=start, target=target, issue=issue):
                    self.assertEqual(self.run_case(issue, code, start=start, target=target), 2)

    def test_ai_mode_shares_the_existing_deployment_lock(self):
        self.assertEqual(self.run_case("locked", 1, target="ai"), 0)

    def test_github_modes_preserve_all_explicit_mode_transitions(self):
        for start in ("fallback", "ai", "bind", "issues"):
            for target in ("fallback", "ai", "bind", "issues"):
                if start in ("fallback", "ai") and target in ("fallback", "ai"):
                    continue
                with self.subTest(start=start, target=target):
                    self.assertEqual(self.run_case("success", 0, changed=True, start=start, target=target), 1)

    def test_github_transitions_restore_previous_mode_after_failures(self):
        for start, target in (("ai", "bind"), ("bind", "issues"), ("issues", "bind"), ("issues", "ai")):
            for issue, code in (("upfail", 1), ("healthfail", 1), ("flagfail", 1), ("interrupted", 143)):
                with self.subTest(start=start, target=target, issue=issue):
                    self.assertEqual(self.run_case(issue, code, start=start, target=target), 2)

    def test_github_secret_and_binding_fail_before_any_app_change(self):
        for issue in ("ghmissing", "ghduplicate", "ghextra", "ghinvalid", "ghnul", "ghspace", "ghcrlf",
                      "ghtoolong", "ghpermission", "ghowner", "ghsymlink", "ghbasekey", "basesettings",
                      "wrongbind", "wrongissues", "basealias", "basejvm"):
            with self.subTest(issue=issue):
                self.assertEqual(self.run_case(issue, 1, start="bind", target="issues"), 0)

    def test_bind_does_not_require_or_load_the_github_secret(self):
        for issue in ("ghmissing", "ghinvalid"):
            with self.subTest(issue=issue):
                self.assertEqual(self.run_case(issue, 0, changed=True, target="bind"), 1)

    def test_current_hidden_execution_or_binding_changes_are_not_legacy_off(self):
        for issue in ("hiddenexecution", "duplicateexecution", "driftbinding", "hiddenkey", "hiddenalias", "futureoverride", "hiddenjvm"):
            with self.subTest(issue=issue):
                self.assertEqual(self.run_case(issue, 1, start="ai", target="bind"), 0)

    def test_github_mode_requires_explicit_mode_and_shared_lock(self):
        for start in ("bind", "issues"):
            with self.subTest(start=start):
                self.assertEqual(self.run_case("success", 1, start=start), 0)
                self.assertEqual(self.run_case("locked", 1, start=start, target="bind"), 0)

    def test_issues_rollback_requires_its_previous_private_secret(self):
        self.assertEqual(self.run_case("ghmissing", 1, start="issues", target="bind"), 0)


if __name__ == "__main__":
    unittest.main()
