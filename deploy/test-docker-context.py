"""Docker 입력 목록의 정적 검사. 실제 포함/제외 의미는 native Docker canary 검사와 구분합니다."""
from pathlib import Path
import shlex
import unittest

ROOT = Path(__file__).resolve().parent.parent


class DockerContextInputsTests(unittest.TestCase):
    def test_deny_all_and_exact_copy_input_exceptions_without_directory_exceptions(self):
        lines = (ROOT / ".dockerignore").read_text(encoding="utf8").splitlines()
        allowed_files = {"Dockerfile", "apps/server/build/libs/server-0.0.1-SNAPSHOT.jar",
                         "apps/server/build/maintenance/maintenance.jar",
                         "apps/server/build/maintenance/mysql-driver.jar", "deploy/healthcheck.sh"}
        self.assertEqual(lines[0], "**")
        self.assertEqual(len(lines), 1 + len(allowed_files))
        self.assertEqual(set(lines[1:]), {"!" + path for path in allowed_files})
        copied = set()
        for line in (ROOT / "Dockerfile").read_text(encoding="utf8").splitlines():
            if line.startswith("COPY "):
                copied.add(next(field for field in shlex.split(line)[1:] if not field.startswith("--")))
        self.assertEqual(copied, allowed_files - {"Dockerfile"})
        for path in ("secrets/app-prod.env", "tmp/retention-cleanup-env.json", "apps/server/build/test-results/test.xml",
                     "apps/server/build/maintenance/unreviewed.jar", "apps/server/src/main/resources/application.yml"):
            self.assertNotIn(path, allowed_files)


if __name__ == "__main__":
    unittest.main(verbosity=2)
