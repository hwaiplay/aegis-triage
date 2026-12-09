"""Mac 전용 기본 off 보관 정리. 한 번에 최대 10개, 불명확 결과는 운영자 확인까지 정지."""
import importlib.util
import json
import os
from pathlib import Path
import re
import stat
import sys
import time
import uuid

SPEC = importlib.util.spec_from_file_location("retention_backups", Path(__file__).with_name("production-backups.py"))
B = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(B)
HASH = re.compile(r"[a-f0-9]{64}")
IMAGE = re.compile(r"sha256:[a-f0-9]{64}")
NETWORK = "aegis-triage-prod-infra"


def require(value, code):
    B.require(value, code)


def image_hash(config, file):
    output = B.run([config["docker"], "run", "--rm", "--network", "none", "--read-only", "--cap-drop", "ALL",
                    "--security-opt", "no-new-privileges", "--entrypoint", "sha256sum", config["image_id"], file],
                   limit=1024, timeout=15).decode("ascii").split()
    require(len(output) == 2 and output[1] == file and HASH.fullmatch(output[0]), "IMAGE_FILE_HASH")
    return output[0]


def public_store(path, expected):
    path = B.absolute(path)
    info = path.lstat()
    require(path.name == "mysql-truststore.p12" and stat.S_ISREG(info.st_mode)
            and info.st_uid == os.getuid() and stat.S_IMODE(info.st_mode) in {0o444, 0o644}, "TRUSTSTORE_PATH")
    require(HASH.fullmatch(expected) and 0 < info.st_size <= 1024 * 1024
            and B.hashlib.sha256(path.read_bytes()).hexdigest() == expected, "TRUSTSTORE_HASH")
    return path


def check_ready(config, root):
    require(config["enabled"] is True and sys.platform == "darwin", "MAC_HOST_REQUIRED")
    require(IMAGE.fullmatch(config["image_id"]) and all(HASH.fullmatch(config[key]) for key in
            ("app_jar_sha256", "maintenance_sha256", "driver_sha256")), "IMAGE_IDENTITY")
    require(isinstance(config["docker"], str) and config["docker"].startswith("/"), "DOCKER_PATH")
    require(root.name == "aegis-triage", "DEPLOYMENT_ROOT")
    floor = B.private(root / "secrets/retention-guard-jars.txt")
    require(floor.stat().st_size <= 6500, "GUARD_FLOOR")
    values = floor.read_text(encoding="ascii").splitlines()
    require(values and all(HASH.fullmatch(value) for value in values)
            and config["app_jar_sha256"] in values, "GUARD_FLOOR")
    for key, file in (("app_jar_sha256", "/app/app.jar"), ("maintenance_sha256", "/app/maintenance.jar"),
                      ("driver_sha256", "/app/mysql-driver.jar")):
        require(image_hash(config, file) == config[key], "IMAGE_FILE_HASH")
    container = B.run([config["docker"], "ps", "--filter", "label=com.docker.compose.project=aegis-triage-app",
                       "--filter", "label=com.docker.compose.service=app", "--format", "{{.ID}}"],
                      timeout=10).decode("ascii").strip()
    require(re.fullmatch(r"[a-f0-9]{12,64}", container), "CURRENT_APP_IDENTITY")
    live = B.run([config["docker"], "inspect", "--format", "{{.Image}}|{{.State.Health.Status}}",
                  container], timeout=10).decode("ascii").strip()
    require(live == config["image_id"] + "|healthy", "CURRENT_APP_IDENTITY")
    env = B.private(config["env_file"])
    require(env.parent == root / "secrets" and env.name == "retention-cleanup.env", "CLEANUP_ENV_PATH")
    require(env.stat().st_size <= 16384, "CLEANUP_ENV_FORMAT")
    keys = []
    database_url = None
    for line in env.read_text(encoding="utf8").splitlines():
        require("=" in line and "\x00" not in line, "CLEANUP_ENV_FORMAT")
        key, value = line.split("=", 1)
        require(key in {"AEGIS_CLEANUP_DB_URL", "AEGIS_CLEANUP_DB_USERNAME", "AEGIS_CLEANUP_DB_PASSWORD",
                        "AEGIS_CLEANUP_DB_TRUSTSTORE_PASSWORD"} and value and key not in keys, "CLEANUP_ENV_FORMAT")
        keys.append(key)
        if key == "AEGIS_CLEANUP_DB_URL":
            database_url = value
    require(database_url is not None and re.fullmatch(r"jdbc:mysql://[^/]+/aegis_triage_prod\?.+", database_url),
            "CLEANUP_PRODUCTION_DATABASE_REQUIRED")
    require(set(keys) >= {"AEGIS_CLEANUP_DB_URL", "AEGIS_CLEANUP_DB_USERNAME", "AEGIS_CLEANUP_DB_PASSWORD"},
            "CLEANUP_ENV_FORMAT")
    truststore = public_store(config["truststore_file"], config["truststore_sha256"])
    initial = config["verified_v8"]
    require(initial["schema_version"] == 8 and initial["tables"] == 17 and initial["business_columns"] == 201
            and HASH.fullmatch(initial["sha256"]), "INITIAL_V8_PROOF")
    backups = B.private(config["encrypted_root"], directory=True)
    initial_manifest = B.manifest(backups, initial["artifact"])
    require(initial_manifest["sha256"] == initial["sha256"]
            and initial_manifest["created_utc"] == initial["created_utc"], "INITIAL_V8_PROOF")
    B.artifact(backups, initial_manifest)
    status = B.read_json(backups / "backup-status.json")
    now = int(time.time())
    require(isinstance(status.get("last_success"), int)
            and initial["created_utc"] <= status["last_success"] <= now
            and now - status["last_success"] <= 48 * 3600, "BACKUP_NOT_FRESH")
    latest = B.records(backups)
    require(latest and latest[-1]["created_utc"] >= status["last_success"] - 5, "BACKUP_PAIR_MISSING")
    B.artifact(backups, latest[-1])
    return env, truststore


def invoke(config, env, truststore, arguments):
    name = "aegis-retention-" + uuid.uuid4().hex
    command = [config["docker"], "run", "--rm", "--name", name,
               "--label", "io.aegis.maintenance=retention-cleanup", "--network", NETWORK,
               "--read-only", "--user", "10001:10001", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
               "--memory", "256m", "--cpus", "0.5", "--pids-limit", "64", "--env-file", str(env),
               "--mount", "type=bind,src=" + str(truststore) + ",dst=/run/secrets/mysql-truststore.p12,readonly",
               "--entrypoint", "java", config["image_id"], "-Duser.timezone=UTC", "-cp",
               "/app/maintenance.jar:/app/mysql-driver.jar", "io.aegistriage.database.RetentionCleanup", *arguments]
    try:
        return B.run(command, limit=16384, timeout=50).decode("ascii")
    finally:
        # 전용 난수 이름만 제거. timeout 뒤 commit 여부는 여기서 단정하지 않습니다.
        saved = B.DEADLINE
        B.DEADLINE = time.monotonic() + 10
        try:
            B.run([config["docker"], "rm", "-f", name], limit=1024, timeout=8)
        except (B.BackupError, OSError):
            pass
        finally:
            B.DEADLINE = saved


def parse_scan(text):
    lines = text.splitlines()
    require(lines and lines[0] == "RETENTION_SCAN_V1\tlimit=10\tdeleteAuthorized=false", "SCAN_FORMAT")
    candidates = []
    for line in lines[1:-1]:
        fields = line.split("\t")
        require(len(fields) == 3 and fields[0] == "CANDIDATE" and fields[1] in {"GROUP", "LEGACY"}
                and re.fullmatch(r"[1-9][0-9]{0,18}", fields[2]), "SCAN_FORMAT")
        candidates.append((fields[1], fields[2]))
    require(len(candidates) <= 10 and len(set(candidates)) == len(candidates), "SCAN_FORMAT")
    require(lines[-1] == "CURSOR\tRESET" or candidates
            and lines[-1] == "CURSOR\t" + "\t".join(candidates[-1]), "SCAN_FORMAT")
    return candidates, lines[-1] == "CURSOR\tRESET"


def execute(config):
    if config.get("enabled") is False:
        return "DISABLED"
    root = B.private(config["deployment_root"], directory=True)
    secrets = B.private(root / "secrets", directory=True)
    with B.lock(root / ".app-deploy.lock"):
        previous = B.read_json(secrets / "retention-cleanup-status.json") if (secrets / "retention-cleanup-status.json").exists() else {}
        require(previous.get("result") != "RECHECK_REQUIRED", "OPERATOR_RECONCILIATION_REQUIRED")
        cursor = previous.get("cursor")
        require(cursor is None or isinstance(cursor, list) and len(cursor) == 2 and cursor[0] in {"GROUP", "LEGACY"}
                and re.fullmatch(r"[1-9][0-9]{0,18}", cursor[1]), "CURSOR_FORMAT")
        env, truststore = check_ready(config, root)
        arguments = ["--scan"] + (["--kind", cursor[0], "--id", cursor[1]] if cursor else [])
        candidates, reset = parse_scan(invoke(config, env, truststore, arguments))
        for kind, identifier in candidates:
            # 호출 전에 영속 중단 표시를 남겨 프로세스가 끊겨도 불명확한 작업을 반복하지 않습니다.
            B.status(secrets, "retention-cleanup", "RECHECK_REQUIRED", reason="APPLY_STARTED",
                     target=[kind, identifier], cursor=cursor)
            text = invoke(config, env, truststore, ["--apply", "--kind", kind, "--id", identifier])
            match = re.fullmatch(r"RETENTION_CLEANUP_V1\tkind=" + kind + r"\tid=" + identifier
                                 + r"\tresult=(DELETED|SKIPPED|NOOP)\treason=[A-Z_,]+\tevents=[0-9]+\trows=[0-9]+\n", text)
            require(match is not None, "APPLY_OUTCOME_REQUIRES_RECHECK")
            cursor = [kind, identifier]
            B.status(secrets, "retention-cleanup", "SUCCESS", cursor=cursor, last_result=match[1])
        B.status(secrets, "retention-cleanup", "SUCCESS", cursor=None if reset else cursor,
                 checked_targets=len(candidates))
    return "SUCCESS"


def main():
    if len(sys.argv) != 2:
        print("RETENTION_SCHEDULE_INVALID_ARGUMENTS", file=sys.stderr)
        return 2
    os.umask(0o077)
    B.DEADLINE = time.monotonic() + 120
    try:
        result = execute(B.read_json(sys.argv[1]))
        print("RETENTION_SCHEDULE_" + result)
        return 0
    except (B.BackupError, OSError, ValueError, KeyError, TypeError, UnicodeError):
        print("RETENTION_SCHEDULE_STOPPED_RECHECK_CONFIGURATION_OR_OUTCOME", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
