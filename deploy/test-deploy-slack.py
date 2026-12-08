"""배포 실패·중단 시 불변 이미지와 기존 설정을 보존하는 경계 검사."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

OLD = "sha256:" + "a" * 64
NEW = "sha256:" + "b" * 64
JAR = "c" * 64
SCRIPT = Path(__file__).with_name("deploy-slack.sh").resolve()
BASH = os.environ.get("BASH_BIN", "bash")
MOCK = r'''#!/usr/bin/env bash
set -eu
if [[ $1 = run ]]; then
  [[ $MODE != incompatible ]] || exit 1
  printf '%s  /app/app.jar\n' "$JAR"
elif [[ $1 = inspect ]]; then
  case "$3" in
    *Config.Env*) printf 'ok\nok\nok\nok\nok\n';;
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
    def run_case(self, mode, expected, changed=False):
        with tempfile.TemporaryDirectory(prefix="slack-deploy-test ") as temporary:
            parent = Path(temporary).resolve()
            root = parent / "aegis-triage"
            root.mkdir()
            (root / "secrets").mkdir()
            (root / "secrets/app-prod.env").write_text(
                "AEGIS_SLACK_WEBHOOK_URL=https://hooks.slack.com/services/fake/fake/SECRET_CANARY\n")
            original = f"AEGIS_APP_IMAGE={OLD}\n"
            (root / ".env.app").write_text(original)
            (root / "compose.app.yml").write_text("services: {app: {}}\n")
            (root / "compose.slack-alerts.yml").write_bytes(
                SCRIPT.with_name("slack-alerts.compose.yml").read_bytes())
            state = parent / "state"
            state.mkdir()
            (state / "image").write_text(OLD + "\n")
            (state / "count").write_text("0\n")
            binaries = parent / "bin"
            binaries.mkdir()
            docker = binaries / "docker"
            write_lf(docker, MOCK)
            docker.chmod(0o755)
            # Windows Git Bash의 chmod는 Unix 권한을 변경하지 않아 권한 판정만 대역 처리
            if os.name == "nt":
                write_lf(binaries / "stat",
                    '#!/usr/bin/env bash\n[[ ${@: -1} = secrets ]] && echo 700 || echo 600\n')
                write_lf(binaries / "install",
                    '#!/usr/bin/env bash\nset -eu\nif [[ $1 = -d ]]; then mkdir -p "${@: -1}"; '
                    'else cp "${@: -2:1}" "${@: -1}"; fi\n')
            else:
                (root / "secrets").chmod(0o700)
                (root / ".env.app").chmod(0o600)
                (root / "secrets/app-prod.env").chmod(0o600)
            if mode == "locked":
                (root / ".app-deploy.lock").mkdir()
            if mode == "wrongmode":
                file = root / "compose.slack-alerts.yml"
                file.write_text(file.read_text().replace('FALLBACK_ONLY: "true"', 'FALLBACK_ONLY: "false"'))
            if mode == "duplicatesecret":
                with (root / "secrets/app-prod.env").open("a") as file:
                    file.write("AEGIS_SLACK_WEBHOOK_URL=\n")
            environment = dict(os.environ, PATH=str(binaries) + os.pathsep + os.environ.get("PATH", ""),
                               MOCK_BIN=shell_path(binaries), DOCKER_BIN=shell_path(docker),
                               STATE=shell_path(state), MODE=mode, JAR=JAR, OLD=OLD)
            result = subprocess.run([BASH, "-c", 'export PATH="$MOCK_BIN:$PATH"; script=$1; shift; source "$script"',
                                     "test", shell_path(SCRIPT), shell_path(root), NEW, JAR], env=environment,
                                    capture_output=True, text=True, encoding="utf-8", timeout=20)
            self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
            self.assertNotIn("SECRET_CANARY", result.stdout + result.stderr)
            self.assertEqual((state / "image").read_text().strip(), NEW if changed else OLD)
            if not changed:
                self.assertEqual((root / ".env.app").read_text(), original)
            self.assertEqual((root / ".app-deploy.lock").exists(), mode == "locked")
            return int((state / "count").read_text())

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


if __name__ == "__main__":
    unittest.main()
