"""합성 데이터만 사용하는 백업 경계 검사. 운영/네트워크/실제 age 호출 없음."""
import importlib.util
from contextlib import contextmanager
import io
import json
import os
from pathlib import Path
import signal
import shlex
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("backups", Path(__file__).with_name("production-backups.py"))
B = importlib.util.module_from_spec(SPEC)
sys.dont_write_bytecode = True
SPEC.loader.exec_module(B)
NAME = "aegis-prod-20261201T000000Z-" + "a" * 32 + ".sql.age"
ENCRYPTED = b"age-encryption.org/v1\n" + b"SYNTHETIC_CIPHERTEXT" * 10


class BackupTests(unittest.TestCase):
  def setUp(self):
    B.DEADLINE = None
    test_root = Path(__file__).resolve().parent.parent / "build/verification"
    test_root.mkdir(parents=True, exist_ok=True)
    self.temporary = tempfile.TemporaryDirectory(prefix="aegis backup 한글 ", dir=test_root)
    self.root = Path(self.temporary.name).resolve()
    if os.name == "nt":
      B.protect_windows(self.root)
    else:
      self.root.chmod(0o700)

  def tearDown(self):
    self.temporary.cleanup()

  def pair(self, name=NAME):
    value = {"name": name, "size": len(ENCRYPTED), "sha256": B.hashlib.sha256(ENCRYPTED).hexdigest(),
             "created_utc": int(time.time()) - 10}
    B.publish(self.root / name, ENCRYPTED)
    B.publish(self.root / (name + ".json"), B.json_bytes(value))
    return value

  @contextmanager
  def fake_ssh(self, responses):
    original = B.run
    pending = iter(responses)
    calls = []

    def command(arguments, *args, **kwargs):
      if arguments[0] == "synthetic-ssh":
        calls.append(arguments)
        return next(pending)
      return original(arguments, *args, **kwargs)

    with patch.object(B, "ssh_arguments", return_value=["synthetic-ssh"]), patch.object(B, "run", side_effect=command):
      yield calls

  def test_binary_pair_and_only_complete_pairs_listed(self):
    value = self.pair()
    B.publish(self.root / NAME.replace("a" * 32, "b" * 32), ENCRYPTED)
    self.assertEqual(B.records(self.root), [value])

  def test_publish_never_overwrites(self):
    self.pair()
    with self.assertRaises(FileExistsError):
      B.publish(self.root / NAME, b"changed")
    self.assertEqual((self.root / NAME).read_bytes(), ENCRYPTED)
    self.assertEqual(list(self.root.glob(".partial-*")), [])

  def test_manifest_hash_tampering_rejected(self):
    value = self.pair()
    (self.root / NAME).write_bytes(ENCRYPTED[:-1] + b"!")
    with self.assertRaisesRegex(B.BackupError, "ARTIFACT_HASH"):
      B.artifact(self.root, value)

  def test_manifest_truncation_rejected(self):
    value = self.pair()
    (self.root / NAME).write_bytes(ENCRYPTED[:-1])
    with self.assertRaisesRegex(B.BackupError, "ARTIFACT_SIZE"):
      B.artifact(self.root, value)

  def test_metadata_fields_size_and_future_time(self):
    value = self.pair()
    for field, replacement in (("size", True), ("size", B.MAX_FILE + 1), ("sha256", "bad"),
                               ("created_utc", int(time.time()) + 1000), ("name", "../escape")):
      changed = {**value, field: replacement}
      with self.subTest(field=field, replacement=replacement), self.assertRaises(B.BackupError):
        B.validate_manifest(changed, NAME)
    with self.assertRaises(B.BackupError):
      B.validate_manifest({**value, "extra": "denied"}, NAME)

  def test_serve_only_exact_list_get(self):
    self.pair()
    for command in ("", "ls", "list ", "get ../secret", "get " + NAME + ";id", "get " + NAME + "\n",
                    "get " + NAME + ".json", "list\nid", "scp -t /tmp/test"):
      with self.subTest(command=command), self.assertRaises(B.BackupError):
        B.serve(self.root, command, io.BytesIO())
    output = io.BytesIO()
    B.serve(self.root, "get " + NAME, output)
    self.assertEqual(output.getvalue(), ENCRYPTED)
    output = io.BytesIO()
    B.serve(self.root, "list", output)
    self.assertEqual(json.loads(output.getvalue())[0]["name"], NAME)

  @unittest.skipIf(os.name == "nt", "Windows symlink privilege is optional")
  def test_symlink_file_and_ancestor_rejected(self):
    other = self.root / "outside"
    other.mkdir(mode=0o700)
    link = self.root / "link"
    link.symlink_to(other, target_is_directory=True)
    with self.assertRaisesRegex(B.BackupError, "PATH_SYMLINK"):
      B.private(link, directory=True)
    (other / "data").write_bytes(b"private")
    with self.assertRaisesRegex(B.BackupError, "PATH_SYMLINK"):
      B.private(link / "data")

  @unittest.skipIf(os.name == "nt", "POSIX permissions only")
  def test_insecure_permissions_rejected(self):
    path = self.root / "file"
    path.write_bytes(b"synthetic")
    path.chmod(0o644)
    with self.assertRaisesRegex(B.BackupError, "PATH_PERMISSIONS"):
      B.private(path)

  def test_native_private_file_permissions(self):
    path = self.root / "file"
    B.write_private(path, b"synthetic")
    self.assertEqual(B.private(path), path)

  @unittest.skipUnless(os.name == "nt", "Windows OpenSSH ACL contract")
  def test_restore_ssh_acl_allows_only_user_system_administrators(self):
    path = self.root / "synthetic-ssh-key"
    B.write_private(path, b"synthetic key")
    prefix = ("$ErrorActionPreference='Stop';$s=[Security.Principal.WindowsIdentity]::GetCurrent().User;"
              "$a=[Security.AccessControl.FileSecurity]::new();$a.SetAccessRuleProtection($true,$false);")
    suffix = ("foreach($id in $ids){$sid=[Security.Principal.SecurityIdentifier]::new($id);"
              "$a.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid,'FullControl','Allow'))};"
              "(Get-Item -LiteralPath $p).SetAccessControl($a)")
    B.powershell(prefix + "$ids=@($s.Value,'S-1-5-18','S-1-5-32-544');" + suffix, path)
    B.windows_acl(path, restore_identity=True)
    with self.assertRaises(B.BackupError):
      B.private(path)
    B.powershell(prefix + "$ids=@($s.Value,'S-1-5-32-545');" + suffix, path)
    with self.assertRaises(B.BackupError):
      B.windows_acl(path, restore_identity=True)

  def test_lock_exclusion_and_owned_cleanup(self):
    with B.lock(self.root / ".backup.lock"):
      with self.assertRaisesRegex(B.BackupError, "LOCKED"):
        with B.lock(self.root / ".backup.lock"):
          self.fail("second lock acquired")
    self.assertFalse((self.root / ".backup.lock").exists())

  def test_status_failure_preserves_last_success(self):
    B.status(self.root, "pull", "SUCCESS", artifacts=1)
    previous = B.read_json(self.root / "pull-status.json")
    B.status(self.root, "pull", "FAILED", reason="TRANSFER_HASH")
    current = B.read_json(self.root / "pull-status.json")
    self.assertEqual(previous["last_success"], current["last_success"])
    self.assertEqual(current["result"], "FAILED")

  def test_capacity_failure_keeps_all_files(self):
    self.pair()
    with patch.object(B, "MAX_TOTAL", 1), self.assertRaisesRegex(B.BackupError, "TOTAL_LIMIT"):
      B.records(self.root)
    self.assertTrue((self.root / NAME).exists())

  def test_subprocess_failure_empty_output_and_bound(self):
    self.assertEqual(B.run([sys.executable, "-c", "pass"]), b"")
    for code in ("raise SystemExit(17)", "print('x'*10000)"):
      with self.subTest(code=code), self.assertRaises(B.BackupError):
        B.run([sys.executable, "-c", code], limit=100)

  def test_subprocess_timeout_and_stderr_not_exposed(self):
    with self.assertRaisesRegex(B.BackupError, "TIMEOUT"):
      B.run([sys.executable, "-c", "import time; time.sleep(3)"], timeout=0.05)
    with self.assertRaisesRegex(B.BackupError, "^PROCESS_FAILED$"):
      B.run([sys.executable, "-c", "import sys;print('SYNTHETIC_SECRET',file=sys.stderr);sys.exit(1)"])

  def test_subprocess_binary_stdin(self):
    data = bytes(range(256)) * 4096
    self.assertEqual(B.run([sys.executable, "-c", "import sys;sys.stdout.buffer.write(sys.stdin.buffer.read())"],
                           data, limit=len(data)), data)

  @unittest.skipUnless(os.name == "nt", "Windows background process launch")
  def test_windows_child_process_has_no_console_window(self):
    with patch.object(B.subprocess, "Popen", wraps=subprocess.Popen) as launch:
      self.assertEqual(B.run([sys.executable, "-c", "print('synthetic')"]).strip(), b"synthetic")
    self.assertEqual(launch.call_args.kwargs["creationflags"], subprocess.CREATE_NO_WINDOW)

  def test_pull_download_hash_and_replay(self):
    value = {"name": NAME, "size": len(ENCRYPTED), "sha256": B.hashlib.sha256(ENCRYPTED).hexdigest(),
             "created_utc": int(time.time()) - 10}
    with self.fake_ssh([B.json_bytes([value]), ENCRYPTED]):
      B.pull({}, self.root)
    with self.fake_ssh([B.json_bytes([value])]) as calls:
      B.pull({}, self.root)
      self.assertEqual(len(calls), 1)
    self.assertEqual(B.artifact(self.root, value), ENCRYPTED)

  def test_pull_corruption_and_bad_manifest_not_published(self):
    value = {"name": NAME, "size": len(ENCRYPTED), "sha256": "a" * 64, "created_utc": int(time.time()) - 10}
    with self.fake_ssh([B.json_bytes([value]), ENCRYPTED]), \
         self.assertRaisesRegex(B.BackupError, "TRANSFER_HASH"):
      B.pull({}, self.root)
    self.assertEqual(list(self.root.glob("*.age*")), [])
    for changed in ({**value, "created_utc": int(time.time()) + 10000}, {**value, "name": "../escape"}):
      with self.fake_ssh([B.json_bytes([changed])]) as calls, \
           self.assertRaises(B.BackupError):
        B.pull({}, self.root)
      self.assertEqual(len(calls), 1)

  def test_ddl_normalization_preserves_constraints_comments(self):
    ddl = "CREATE TABLE `TB_TEST` (\n`ID` BIGINT AUTO_INCREMENT COMMENT '한글 AUTO_INCREMENT=12 ' \n) ENGINE=InnoDB AUTO_INCREMENT=12 DEFAULT CHARSET=utf8mb4"
    actual = B.normalize_ddl(ddl)
    self.assertNotIn("ENGINE=InnoDB AUTO_INCREMENT=12", actual)
    self.assertIn("BIGINT AUTO_INCREMENT COMMENT '한글 AUTO_INCREMENT=12 '", actual)

  def test_restore_wrong_key_never_opens_ssh(self):
    self.pair()
    identity = self.root / "synthetic-identity"
    B.write_private(identity, b"synthetic identity")
    expectation = self.root / "expected.json"
    tables = {"TB_TEST_" + str(index): "synthetic DDL" for index in range(15)}
    tables["flyway_schema_history"] = "synthetic Flyway DDL"
    B.write_private(expectation, B.json_bytes({"schema": "aegis_triage_prod", "schema_version": 7,
                                            "business_columns": 195, "mysql_image": B.IMAGE, "tables": tables}))
    original = B.run

    def command(arguments, *args, **kwargs):
      if arguments[0] == "synthetic-age":
        raise B.BackupError("WRONG_KEY")
      return original(arguments, *args, **kwargs)

    with patch.object(B, "age_tool", return_value="synthetic-age"), patch.object(B, "run", side_effect=command), \
         patch.object(B, "ssh_arguments") as ssh, self.assertRaisesRegex(B.BackupError, "WRONG_KEY"):
      B.restore({"identity_file": str(identity), "docker": "/synthetic/docker"}, self.root, NAME, expectation)
    ssh.assert_not_called()

  def test_restore_two_isolated_snapshots_and_cleanup_on_import_failure(self):
    self._restore_two_isolated_snapshots(7)

  def test_restore_v8_preserves_v7_checks_and_verifies_guard_schema(self):
    self._restore_two_isolated_snapshots(8)

  def test_restore_readiness_timeout_stops_before_retry_or_import_and_cleans_owned_container(self):
    self._restore_two_isolated_snapshots(8, readiness_error="TIMEOUT")

  def test_restore_readiness_interrupt_stops_before_retry_or_import_and_cleans_owned_container(self):
    self._restore_two_isolated_snapshots(8, readiness_error="INTERRUPTED")

  def test_restore_readiness_output_limit_stops_before_retry_or_import_and_cleans_owned_container(self):
    self._restore_two_isolated_snapshots(8, readiness_error="OUTPUT_LIMIT")

  def test_restore_readiness_io_failure_stops_before_retry_or_import_and_cleans_owned_container(self):
    self._restore_two_isolated_snapshots(8, readiness_error="PROCESS_IO")

  def test_restore_startup_failure_can_retry_then_restore_and_clean_both_containers(self):
    self._restore_two_isolated_snapshots(8, readiness_error="PROCESS_FAILED")

  def test_restore_expired_deadline_stops_before_retry_sleep_and_cleans_owned_container(self):
    self._restore_two_isolated_snapshots(8, readiness_error="PROCESS_FAILED", expire_before_retry=True)

  def _restore_two_isolated_snapshots(self, version, readiness_error=None, expire_before_retry=False):
    self.pair()
    identity = self.root / "synthetic-identity"
    B.write_private(identity, b"synthetic identity")
    expectation = self.root / "expected.json"
    tables = {"TB_TEST_" + str(index): "CREATE TABLE `TB_TEST_" + str(index) + "` (\n `ID` int COMMENT '한글'\n) ENGINE=InnoDB"
              for index in range(15)}
    tables["flyway_schema_history"] = "CREATE TABLE `flyway_schema_history` (\n `version` int\n) ENGINE=InnoDB"
    if version == 8:
      tables["TB_TRIAGE_REPLAY_GUARD"] = "CREATE TABLE `TB_TRIAGE_REPLAY_GUARD` (`ID` int) ENGINE=InnoDB"
    columns = 201 if version == 8 else 195
    flyway = [{"version": str(index), "checksum": index * 10, "success": 1} for index in range(1, version + 1)]
    B.write_private(expectation, B.json_bytes({"schema": "aegis_triage_prod", "schema_version": version,
                                            "business_columns": columns, "mysql_image": B.IMAGE,
                                            "tables": tables, "flyway": flyway}))
    original = B.run
    created = []
    removed = []
    ready_attempts = []
    imports = []
    pending_error = readiness_error
    fail_import = False

    def command(arguments, data=None, **kwargs):
      nonlocal pending_error
      if arguments[0] == "synthetic-age":
        return b"-- synthetic SQL"
      if arguments[0] != "synthetic-ssh":
        return original(arguments, data, **kwargs)
      remote = shlex.split(arguments[-1])
      self.assertEqual(remote[0], "/synthetic/docker")
      remote[0] = "docker"
      if remote[:2] == ["docker", "run"]:
        self.assertIn("none", remote)
        self.assertNotIn("--publish", remote)
        self.assertNotIn("--volume", remote)
        created.append(remote[remote.index("--name") + 1])
        return b"synthetic-container-id"
      if remote[:2] == ["docker", "inspect"]:
        return created[-1].encode()
      if remote[:2] == ["docker", "rm"]:
        removed.append(remote[-1])
        return b""
      if remote[:3] == ["docker", "image", "inspect"]:
        return b"[]"
      self.assertEqual(remote[:3], ["docker", "exec", "-i"])
      if "--execute" not in remote:
        imports.append(remote[3])
        if fail_import:
          raise B.BackupError("IMPORT_FAILED")
        self.assertEqual(data, b"-- synthetic SQL")
        return b""
      query = remote[-1]
      if query == "SELECT 1":
        ready_attempts.append(remote[3])
        if pending_error:
          error, pending_error = pending_error, None
          if expire_before_retry:
            B.DEADLINE = time.monotonic()
          raise B.BackupError(error)
        return b"1"
      if "information_schema.TABLES" in query:
        return "\n".join(sorted(tables)).encode()
      if "information_schema.COLUMNS" in query:
        return str(columns).encode()
      if "JSON_OBJECT" in query:
        return b"\n".join(B.json_bytes(row).strip() for row in flyway)
      table = query.split("`")[1]
      if query.startswith("SHOW"):
        return (table + "\t" + tables[table]).encode()
      if query.startswith("CHECKSUM"):
        return ("aegis_triage_prod." + table + "\t1234").encode()
      return b"1"

    with patch.object(B, "age_tool", return_value="synthetic-age"), patch.object(B, "run", side_effect=command), \
         patch.object(B, "ssh_arguments", return_value=["synthetic-ssh"]), patch.object(B.time, "sleep") as sleep:
      if expire_before_retry or readiness_error not in (None, "PROCESS_FAILED"):
        expected = "TIMEOUT" if expire_before_retry else readiness_error
        with self.assertRaisesRegex(B.BackupError, "^" + expected + "$"):
          B.restore({"identity_file": str(identity), "docker": "/synthetic/docker"}, self.root, NAME, expectation)
        self.assertEqual(len(ready_attempts), 1)
        self.assertEqual(imports, [])
        sleep.assert_not_called()
        self.assertEqual(len(created), 1)
        self.assertEqual(created, removed)
        return
      B.restore({"identity_file": str(identity), "docker": "/synthetic/docker"}, self.root, NAME, expectation)
      self.assertEqual(len(created), 2)
      self.assertEqual(created, removed)
      self.assertEqual(len(imports), 2)
      self.assertEqual(len(ready_attempts), 3 if readiness_error else 2)
      self.assertEqual(sleep.call_count, 1 if readiness_error else 0)
      fail_import = True
      with self.assertRaisesRegex(B.BackupError, "IMPORT_FAILED"):
        B.restore({"identity_file": str(identity), "docker": "/synthetic/docker"}, self.root, NAME, expectation)
      self.assertEqual(len(created), 3)
      self.assertEqual(created, removed)

  def test_force_is_rejected_for_non_backup_without_loading_secrets(self):
    with patch.object(sys, "argv", ["backups", "pull", "--force"]), \
         patch.object(B, "read_json") as load, patch("sys.stderr", new_callable=io.StringIO):
      self.assertEqual(B.main(), 1)
    load.assert_not_called()

  @unittest.skipIf(os.name == "nt", "scheduled dump is POSIX only")
  def test_backup_dump_crypto_failure_empty_and_lock_cleanup(self):
    project = self.root / "aegis-triage"
    project.mkdir(mode=0o700)
    recipient = self.root / "recipient"
    B.write_private(recipient, b"age1syntheticpqrecipient")
    config = {"recipient_file": str(recipient), "project_root": str(project), "deployment_root": str(project)}
    encrypted_root = self.root / "encrypted"
    encrypted_root.mkdir(mode=0o700)
    for responses in ([ENCRYPTED, b""], [ENCRYPTED, B.BackupError("DUMP_FAILURE")],
                      [ENCRYPTED, b"-- synthetic SQL", B.BackupError("CRYPTO_FAILURE")]):
      with patch.object(B, "age_tool", return_value="age"), patch.object(B, "run", side_effect=responses), \
           self.assertRaises(B.BackupError):
        B.backup(config, encrypted_root)
      self.assertFalse((project / ".app-deploy.lock").exists())
      self.assertEqual(list(encrypted_root.glob("*.age*")), [])
    with patch.object(B, "age_tool", return_value="age"), \
         patch.object(B, "run", side_effect=[ENCRYPTED, b"-- synthetic SQL", ENCRYPTED]):
      B.backup(config, encrypted_root)
    self.assertEqual(len(B.records(encrypted_root)), 1)
    with patch.object(B, "age_tool", return_value="age"), patch.object(B, "run", return_value=ENCRYPTED) as command:
      B.backup(config, encrypted_root)
      self.assertEqual(command.call_count, 1)
    with patch.object(B, "age_tool", return_value="age"), \
         patch.object(B, "run", side_effect=[ENCRYPTED, b"-- immediate V8 SQL", ENCRYPTED]):
      B.backup(config, encrypted_root, force=True)
    self.assertEqual(len(B.records(encrypted_root)), 2)
    with patch.object(B, "age_tool", return_value="age"), patch.object(B, "run", return_value=ENCRYPTED), \
         patch.object(B, "MAX_TOTAL", 1), self.assertRaisesRegex(B.BackupError, "TOTAL_LIMIT"):
      B.backup(config, encrypted_root, force=True)
    self.assertEqual(len(list(encrypted_root.glob("*.sql.age"))), 2)
    self.assertFalse(list(encrypted_root.glob("*.sql")))


if __name__ == "__main__":
  unittest.main(verbosity=2)
