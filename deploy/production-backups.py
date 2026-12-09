#!/usr/bin/env python3
"""운영 전용 age 백업·제한 다운로드·호스트 밖 복사·격리 복원. Python 3.9+."""
import argparse
import base64
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import signal
import stat
import subprocess
import sys
import threading
import time
import uuid

MAX_FILE = 256 * 1024 * 1024
MAX_TOTAL = 1024 * 1024 * 1024
MAX_METADATA = 1024 * 1024
INTERVAL = 23 * 60 * 60
TIMEOUT = 300
IMAGE = "mysql:8.4.11@sha256:85b9bf2e29cf836ecb8c2a15a935d4ba0c606631dff1dd79531a11983c638f2a"
NAME = re.compile(r"aegis-prod-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{32}\.sql\.age\Z")
TABLE = re.compile(r"(?:[A-Z][A-Z0-9_]*|flyway_schema_history)\Z")
DEADLINE = None


class BackupError(Exception):
  pass


def require(condition, code):
  if not condition:
    raise BackupError(code)


def run(arguments, data=None, limit=MAX_METADATA, timeout=TIMEOUT):
  """입출력 상한·종료 코드·전체 시간 제한, 자식 stderr 원문 비노출."""
  if DEADLINE is not None:
    timeout = min(timeout, DEADLINE - time.monotonic())
  require(timeout > 0, "TIMEOUT")
  options = {"start_new_session": True} if os.name != "nt" else {"creationflags": subprocess.CREATE_NO_WINDOW}
  process = subprocess.Popen(arguments, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                             stderr=subprocess.DEVNULL, **options)
  output = bytearray()
  failed = []

  def read():
    try:
      while True:
        chunk = process.stdout.read(min(65536, limit + 1 - len(output)))
        if not chunk:
          break
        output.extend(chunk)
        if len(output) > limit:
          failed.append("OUTPUT_LIMIT")
          process.kill()
          break
    except OSError:
      failed.append("PROCESS_IO")

  def write():
    try:
      if data:
        process.stdin.write(data)
    except (BrokenPipeError, OSError):
      failed.append("PROCESS_INPUT")
    finally:
      try:
        process.stdin.close()
      except (BrokenPipeError, OSError):
        failed.append("PROCESS_INPUT")

  reader = threading.Thread(target=read, daemon=True)
  writer = threading.Thread(target=write, daemon=True)
  reader.start()
  writer.start()
  try:
    try:
      code = process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
      raise BackupError("TIMEOUT") from None
    reader.join(timeout=1)
    writer.join(timeout=1)
    require(not reader.is_alive() and not writer.is_alive(), "PROCESS_IO")
    require(not failed and code == 0, failed[0] if failed else "PROCESS_FAILED")
    return bytes(output)
  finally:
    if os.name != "nt":
      try:
        os.killpg(process.pid, signal.SIGKILL)
      except ProcessLookupError:
        pass
    elif process.poll() is None:
      process.kill()
    process.wait()
    reader.join(timeout=1)
    writer.join(timeout=1)
    process.stdout.close()


def absolute(path):
  path = Path(path).expanduser().absolute()
  require(path == path.resolve(), "PATH_SYMLINK")
  return path


def powershell(script, path):
  prefix = "$p='" + str(path).replace("'", "''") + "';"
  encoded = base64.b64encode((prefix + script).encode("utf-16le")).decode("ascii")
  return run(["powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded])


def protect_windows(path):
  script = ("$ErrorActionPreference='Stop';$s=[Security.Principal.WindowsIdentity]::GetCurrent().User;"
            "$i=Get-Item -LiteralPath $p;"
            "if($i.PSIsContainer){$a=[Security.AccessControl.DirectorySecurity]::new()}"
            "else{$a=[Security.AccessControl.FileSecurity]::new()};"
            "$a.SetAccessRuleProtection($true,$false);"
            "if($i.PSIsContainer){$r=[Security.AccessControl.FileSystemAccessRule]::new("
            "$s,'FullControl','ContainerInherit,ObjectInherit','None','Allow')}"
            "else{$r=[Security.AccessControl.FileSystemAccessRule]::new($s,'FullControl','Allow')};"
            "$a.SetAccessRule($r);$i.SetAccessControl($a)")
  powershell(script, path)


def private(path, directory=False, create=False):
  path = absolute(path)
  if create and not path.exists():
    private(path.parent, directory=True)
    path.mkdir(mode=0o700)
  info = path.lstat()
  require(stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode), "PATH_TYPE")
  if os.name == "nt":
    windows_acl(path)
  else:
    require(info.st_uid == os.getuid() and stat.S_IMODE(info.st_mode) == (0o700 if directory else 0o600),
            "PATH_PERMISSIONS")
  return path


def windows_acl(path, restore_identity=False):
  # 수동 복원 SSH 키만 Windows OpenSSH의 SYSTEM/Administrators ACL 허용
  allowed = "@($s,'S-1-5-18','S-1-5-32-544')" if restore_identity else "@($s)"
  script = ("$ErrorActionPreference='Stop';$a=Get-Acl -LiteralPath $p;"
              "$s=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value;"
              "$allowed=" + allowed + ";"
              "if($a.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $s -or "
              "!$a.AreAccessRulesProtected){exit 1};"
              "foreach($r in $a.Access){if($r.IdentityReference.Translate([Security.Principal.SecurityIdentifier]).Value "
              "-notin $allowed -or $r.AccessControlType -ne 'Allow'){exit 1}};if($a.Access.Count -eq 0){exit 1}")
  powershell(script, path)


def json_bytes(value):
  return (json.dumps(value, ensure_ascii=False, sort_keys=True) + "\n").encode("utf-8")


def read_json(path):
  path = private(path)
  require(path.stat().st_size <= MAX_METADATA, "METADATA_LIMIT")
  return json.loads(path.read_bytes())


def write_private(path, content):
  descriptor = os.open(str(path), os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
  try:
    with os.fdopen(descriptor, "wb") as output:
      if os.name == "nt":
        protect_windows(path)
      output.write(content)
      output.flush()
      os.fsync(output.fileno())
    private(path)
  except BaseException:
    path.unlink()
    raise


def publish(path, content):
  temporary = path.parent / (".partial-" + uuid.uuid4().hex)
  try:
    write_private(temporary, content)
    # 같은 파일시스템의 hard link를 사용한 원자·덮어쓰기 없는 공개
    os.link(str(temporary), str(path))
  finally:
    if temporary.exists():
      temporary.unlink()


def status(root, operation, result, **fields):
  path = root / (operation + "-status.json")
  previous = read_json(path) if path.exists() else {}
  value = {"operation": operation, "result": result, "checked_at": int(time.time()), **fields}
  if "last_success" in previous:
    value["last_success"] = previous["last_success"]
  if result == "SUCCESS":
    value["last_success"] = int(time.time())
  temporary = root / (".status-" + uuid.uuid4().hex)
  try:
    write_private(temporary, json_bytes(value))
    os.replace(str(temporary), str(path))
  finally:
    if temporary.exists():
      temporary.unlink()


@contextmanager
def lock(path):
  try:
    path.mkdir(mode=0o700)
  except FileExistsError:
    raise BackupError("LOCKED") from None
  try:
    if os.name == "nt":
      protect_windows(path)
    private(path, directory=True)
    yield
  finally:
    path.rmdir()


def total_size(root):
  size = 0
  for path in root.iterdir():
    if path.is_dir() and path.name == ".backup.lock":
      private(path, directory=True)
      continue
    private(path)
    size += path.stat().st_size
  return size


def manifest(root, name):
  require(isinstance(name, str) and NAME.fullmatch(name), "ARTIFACT_NAME")
  value = read_json(root / (name + ".json"))
  return validate_manifest(value, name)


def validate_manifest(value, name):
  require(isinstance(value, dict), "MANIFEST_FIELDS")
  require(set(value) == {"name", "size", "sha256", "created_utc"}, "MANIFEST_FIELDS")
  require(value["name"] == name and type(value["size"]) is int and 0 < value["size"] <= MAX_FILE,
          "MANIFEST_SIZE")
  require(isinstance(value["sha256"], str) and re.fullmatch(r"[a-f0-9]{64}", value["sha256"]), "MANIFEST_HASH")
  require(type(value["created_utc"]) is int and 0 < value["created_utc"] <= int(time.time()), "MANIFEST_TIME")
  return value


def artifact(root, value):
  path = private(root / value["name"])
  require(path.stat().st_size == value["size"], "ARTIFACT_SIZE")
  data = path.read_bytes()
  require(hashlib.sha256(data).hexdigest() == value["sha256"], "ARTIFACT_HASH")
  require(data.startswith(b"age-encryption.org/v1\n"), "ARTIFACT_FORMAT")
  return data


def records(root):
  values = []
  require(total_size(root) <= MAX_TOTAL, "TOTAL_LIMIT")
  for path in sorted(root.glob("*.sql.age.json")):
    value = manifest(root, path.name[:-5])
    artifact(root, value)
    values.append(value)
  require(len(json_bytes(values)) <= MAX_METADATA, "LIST_LIMIT")
  return values


def age_tool(config):
  age = absolute(config["age"])
  require(age.is_file(), "AGE_MISSING")
  if os.name != "nt":
    info = age.stat()
    require(info.st_uid == os.getuid() and info.st_mode & 0o022 == 0 and os.access(str(age), os.X_OK),
            "AGE_PERMISSIONS")
  require(run([str(age), "--version"]).strip() in (b"v1.4.0", b"1.4.0"), "AGE_VERSION")
  return str(age)


def backup(config, root, force=False):
  require(os.name != "nt", "BACKUP_HOST")
  age = age_tool(config)
  recipient = private(config["recipient_file"])
  require(0 < recipient.stat().st_size <= 4096, "RECIPIENT_FORMAT")
  text = recipient.read_text(encoding="ascii").strip()
  require(text.startswith("age1") and not any(character.isspace() for character in text), "RECIPIENT_FORMAT")
  # 수신자·도구의 실제 암호화 성공을 dump 전에 확인
  require(run([age, "-R", str(recipient)], b"preflight").startswith(b"age-encryption.org/v1\n"), "AGE_PREFLIGHT")
  project = absolute(config["project_root"])
  deployment = absolute(config["deployment_root"])
  require(deployment.name == "aegis-triage" and deployment.is_dir(), "DEPLOYMENT_ROOT")
  with lock(deployment / ".app-deploy.lock"), lock(root / ".backup.lock"):
    values = records(root)
    now = int(time.time())
    previous = read_json(root / "backup-status.json") if (root / "backup-status.json").exists() else {}
    latest = max([value["created_utc"] for value in values] + [previous.get("last_success", 0)])
    require(now >= latest, "CLOCK_REVERSED")
    if not force and latest and now - latest < INTERVAL:
      status(root, "backup", "NOT_DUE", latest_artifact=values[-1]["name"] if values else None)
      return
    # 예약 상한으로 용량 부족을 dump 전 거부, 보관 파일 자동 삭제 없음
    require(total_size(root) + MAX_FILE + MAX_METADATA <= MAX_TOTAL, "TOTAL_LIMIT")
    sql = run(["/bin/bash", str(project / "deploy/backup-prod-db.sh"), "--stdout"], limit=MAX_FILE)
    require(sql.strip(), "EMPTY_DUMP")
    encrypted = run([age, "-R", str(recipient)], sql, limit=MAX_FILE)
    require(encrypted.startswith(b"age-encryption.org/v1\n") and len(encrypted) > 100, "EMPTY_ENCRYPTION")
    name = "aegis-prod-" + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ-") + uuid.uuid4().hex + ".sql.age"
    value = {"name": name, "size": len(encrypted), "sha256": hashlib.sha256(encrypted).hexdigest(),
             "created_utc": int(time.time())}
    publish(root / name, encrypted)
    publish(root / (name + ".json"), json_bytes(value))
    artifact(root, manifest(root, name))
    status(root, "backup", "SUCCESS", artifact=name)


def serve(root, command, output):
  if command == "list":
    output.write(json_bytes(records(root)))
    return
  match = re.fullmatch(r"get (aegis-prod-[0-9]{8}T[0-9]{6}Z-[a-f0-9]{32}\.sql\.age)", command)
  require(match is not None, "COMMAND_DENIED")
  value = manifest(root, match[1])
  output.write(artifact(root, value))


def ssh_arguments(config, restore=False):
  if restore and os.name == "nt":
    identity = absolute(config["restore_ssh_identity"])
    require(stat.S_ISREG(identity.lstat().st_mode), "PATH_TYPE")
    windows_acl(identity, restore_identity=True)
  else:
    identity = private(config["restore_ssh_identity"] if restore else config["ssh_identity"])
  known = private(config["known_hosts"])
  host = config["ssh_host"]
  require(isinstance(host, str) and re.fullmatch(r"[a-zA-Z0-9_.@-]+", host) and not host.startswith("-"), "SSH_HOST")
  return [config["ssh"], "-T", "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes", "-o", "StrictHostKeyChecking=yes",
          "-o", "ConnectTimeout=15", "-o", "ConnectionAttempts=1", "-o", "ServerAliveInterval=15",
          "-o", "ServerAliveCountMax=2", "-o", "UserKnownHostsFile=" + str(known), "-i", str(identity), host]


def pull(config, root):
  with lock(root / ".backup.lock"):
    require(total_size(root) <= MAX_TOTAL, "TOTAL_LIMIT")
    remote = json.loads(run(ssh_arguments(config) + ["list"]))
    require(isinstance(remote, list) and len(json_bytes(remote)) <= MAX_METADATA, "LIST_FORMAT")
    names = set()
    for value in remote:
      name = value.get("name") if isinstance(value, dict) else None
      require(isinstance(name, str) and NAME.fullmatch(name) and name not in names, "ARTIFACT_NAME")
      validate_manifest(value, name)
      names.add(name)
    received = []
    copied = 0
    for value in remote:
      require(isinstance(value, dict), "MANIFEST_FIELDS")
      name = value.get("name")
      require(isinstance(name, str) and NAME.fullmatch(name), "ARTIFACT_NAME")
      metadata = root / (name + ".json")
      if metadata.exists():
        require(manifest(root, name) == value, "MANIFEST_CHANGED")
        artifact(root, value)
        received.append(name)
        continue
      require(type(value.get("size")) is int and 0 < value["size"] <= MAX_FILE, "MANIFEST_SIZE")
      require(total_size(root) + value["size"] + MAX_METADATA <= MAX_TOTAL, "TOTAL_LIMIT")
      # 전송 완료·해시 검증 전 파일 공개 금지
      encrypted = run(ssh_arguments(config) + ["get " + name], limit=MAX_FILE)
      require(len(encrypted) == value["size"] and hashlib.sha256(encrypted).hexdigest() == value.get("sha256"),
              "TRANSFER_HASH")
      require(encrypted.startswith(b"age-encryption.org/v1\n"), "ARTIFACT_FORMAT")
      if (root / name).exists():
        require(private(root / name).read_bytes() == encrypted, "ARTIFACT_COLLISION")
      else:
        publish(root / name, encrypted)
      publish(metadata, json_bytes(value))
      manifest(root, name)
      received.append(name)
      copied += 1
    require(received, "NO_BACKUPS")
    latest = max(value["created_utc"] for value in remote)
    status(root, "pull", "SUCCESS" if copied else "CURRENT", artifacts=len(received),
           copied=copied, latest_backup_utc=latest)


def normalize_ddl(ddl):
  # 테이블 옵션의 증가 카운터만 제외, 컬럼 속성·주석·제약 보존
  return re.sub(r"^(\) ENGINE=[A-Za-z0-9_]+) AUTO_INCREMENT=[0-9]+(?= |$)", r"\1", ddl, flags=re.MULTILINE)


def restore(config, root, name, expectation):
  global DEADLINE
  docker = config["docker"]
  require(isinstance(docker, str) and docker.startswith("/") and "\n" not in docker, "DOCKER_PATH")
  age = age_tool(config)
  identity = private(config["identity_file"])
  expected = read_json(expectation)
  versions = {7: (195, 16), 8: (201, 17)}
  version = expected["schema_version"]
  require(version in versions, "EXPECTATION_VERSION")
  columns_expected, tables_expected = versions[version]
  require(expected["schema"] == "aegis_triage_prod" and expected["business_columns"] == columns_expected
          and expected["mysql_image"] == IMAGE, "EXPECTATION_VERSION")
  require(len(expected["tables"]) == tables_expected and all(TABLE.fullmatch(table) for table in expected["tables"])
          and (("TB_TRIAGE_REPLAY_GUARD" in expected["tables"]) == (version == 8)), "EXPECTATION_TABLES")
  encrypted = artifact(root, manifest(root, name))
  # age의 최종 인증 성공 후에만 복원용 프로세스에 평문 전달
  sql = run([age, "-d", "-i", str(identity)], encrypted, limit=MAX_FILE)
  require(sql.strip(), "EMPTY_DECRYPTION")
  ssh = ssh_arguments(config, restore=True)

  def remote(arguments, data=None):
    require(arguments[0] == "docker", "RESTORE_COMMAND")
    arguments = [docker] + arguments[1:]
    return run(ssh + [shlex.join(arguments)], data=data)

  snapshots = []
  for _ in range(2):
    container = "aegis-backup-restore-" + uuid.uuid4().hex
    label = "io.aegistriage.backup-restore=" + container
    created = False
    try:
      remote(["docker", "image", "inspect", IMAGE])
      created = True
      remote(["docker", "run", "-d", "--pull", "never", "--name", container, "--label", label,
              "--network", "none", "--memory", "768m", "--cpus", "1", "--pids-limit", "256",
              "--tmpfs", "/var/lib/mysql:rw,size=536870912", "--env", "MYSQL_ALLOW_EMPTY_PASSWORD=yes",
              "--env", "MYSQL_DATABASE=aegis_triage_prod", IMAGE, "--mysqlx=OFF",
              "--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
              "--innodb-buffer-pool-size=134217728"])

      def mysql(query=None, content=None):
        arguments = ["docker", "exec", "-i", container, "mysql", "--user=root", "--default-character-set=utf8mb4",
                     "--batch", "--raw", "--skip-column-names", "aegis_triage_prod"]
        if query is not None:
          arguments += ["--execute", query]
        return remote(arguments, content).decode("utf-8").strip()

      ready = False
      for attempt in range(60):
        require(DEADLINE is None or time.monotonic() < DEADLINE, "TIMEOUT")
        try:
          mysql("SELECT 1")
          ready = True
          break
        except BackupError as error:
          if str(error) != "PROCESS_FAILED":
            raise
          if attempt < 59:
            require(DEADLINE is None or DEADLINE - time.monotonic() >= 1, "TIMEOUT")
            time.sleep(1)
      require(ready, "RESTORE_NOT_READY")
      mysql(content=sql)
      tables = mysql("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='aegis_triage_prod' ORDER BY TABLE_NAME").splitlines()
      require(set(tables) == set(expected["tables"]), "RESTORE_TABLES")
      columns = mysql("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='aegis_triage_prod' AND TABLE_NAME <> 'flyway_schema_history'")
      require(columns == str(columns_expected), "RESTORE_COLUMNS")
      flyway = [json.loads(line) for line in mysql("SELECT JSON_OBJECT('version',version,'checksum',checksum,'success',success) FROM flyway_schema_history ORDER BY installed_rank").splitlines()]
      require(flyway == expected["flyway"] and [row["version"] for row in flyway] == [str(v) for v in range(1, version + 1)]
              and all(row["success"] == 1 for row in flyway), "RESTORE_FLYWAY")
      snapshot = {}
      for table in tables:
        require(TABLE.fullmatch(table), "RESTORE_TABLE_NAME")
        ddl = mysql("SHOW CREATE TABLE `" + table + "`").split("\t", 1)[1]
        require(normalize_ddl(ddl) == normalize_ddl(expected["tables"][table]), "RESTORE_DDL")
        checksum = mysql("CHECKSUM TABLE `" + table + "`")
        count = mysql("SELECT COUNT(*) FROM `" + table + "`")
        require(re.fullmatch(r"aegis_triage_prod\." + re.escape(table) + r"\t[0-9]+", checksum)
                and re.fullmatch(r"[0-9]+", count), "RESTORE_CHECKSUM")
        snapshot[table] = {"ddl": ddl, "checksum": checksum, "rows": count}
      snapshots.append(snapshot)
    finally:
      if created:
        # 전체 작업 제한이 지나도 자신이 만든 격리 컨테이너의 제거는 별도 제한 내 시도
        previous_deadline = DEADLINE
        DEADLINE = time.monotonic() + 30
        try:
          actual = remote(["docker", "inspect", "--format", '{{ index .Config.Labels "io.aegistriage.backup-restore" }}', container]).decode().strip()
          require(actual == container, "RESTORE_CLEANUP_IDENTITY")
          remote(["docker", "rm", "-fv", container])
        finally:
          DEADLINE = previous_deadline
  require(snapshots[0] == snapshots[1], "RESTORE_ROUNDTRIP")
  status(root, "restore", "SUCCESS", artifact=name, tables=tables_expected, business_columns=columns_expected,
         snapshot_sha256=hashlib.sha256(json_bytes(snapshots[0])).hexdigest())


def main():
  global DEADLINE
  parser = argparse.ArgumentParser(description=__doc__)
  parser.add_argument("operation", choices=("backup", "pull", "serve", "restore"))
  parser.add_argument("--config")
  parser.add_argument("--root")
  parser.add_argument("--artifact")
  parser.add_argument("--expectation")
  parser.add_argument("--force", action="store_true", help="Explicit immediate backup; scheduled runs omit this flag.")
  args = parser.parse_args()
  os.umask(0o077)
  DEADLINE = time.monotonic() + TIMEOUT
  root = None
  try:
    require(not args.force or args.operation == "backup", "ARGUMENTS")
    if args.operation == "serve":
      require(args.root and not args.config and not args.artifact and not args.expectation, "ARGUMENTS")
      root = private(args.root, directory=True)
      serve(root, os.environ.get("SSH_ORIGINAL_COMMAND", ""), sys.stdout.buffer)
      return 0
    require(args.config and not args.root, "ARGUMENTS")
    config = read_json(args.config)
    root = private(config["encrypted_root"], directory=True)
    if args.operation == "backup":
      backup(config, root, force=args.force)
    elif args.operation == "pull":
      pull(config, root)
    else:
      require(args.artifact and args.expectation, "ARGUMENTS")
      with lock(root / ".backup.lock"):
        restore(config, root, args.artifact, args.expectation)
    print(args.operation.upper() + "_OK")
    return 0
  except (BackupError, OSError, ValueError, KeyError, TypeError) as error:
    DEADLINE = time.monotonic() + 15
    code = str(error) if isinstance(error, BackupError) else "CONFIG_OR_IO_FAILED"
    if root is not None and args.operation != "serve":
      try:
        status(root, args.operation, "FAILED", reason=code)
      except (BackupError, OSError, ValueError, KeyError, TypeError):
        code += "_STATUS_UNAVAILABLE"
    print(code, file=sys.stderr)
    return 1


if __name__ == "__main__":
  def interrupted(signum, frame):
    raise BackupError("INTERRUPTED")
  signal.signal(signal.SIGTERM, interrupted)
  signal.signal(signal.SIGINT, interrupted)
  if hasattr(signal, "SIGALRM"):
    def timed_out(signum, frame):
      raise BackupError("TIMEOUT")
    signal.signal(signal.SIGALRM, timed_out)
    signal.alarm(TIMEOUT)
  sys.exit(main())
