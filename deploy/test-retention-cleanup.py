"""합성 경로/대역 Docker만 사용. 실제 DB·정리·예약 등록 없음."""
import importlib.util
from contextlib import contextmanager
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("cleanup", Path(__file__).with_name("retention-cleanup.py"))
C = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(C)
SCAN = "RETENTION_SCAN_V1\tlimit=10\tdeleteAuthorized=false\n"


class CleanupScheduleTests(unittest.TestCase):
    def test_default_off_never_reads_secrets_or_invokes_docker(self):
        with patch.object(C.B, "run") as run, patch.object(C, "check_ready") as ready:
            self.assertEqual(C.execute({"enabled": False}), "DISABLED")
        run.assert_not_called()
        ready.assert_not_called()

    def test_scan_accepts_only_bounded_numeric_targets_and_cursor(self):
        self.assertEqual(C.parse_scan(SCAN + "CANDIDATE\tGROUP\t3\nCURSOR\tGROUP\t3\n"),
                         ([("GROUP", "3")], False))
        for text in (SCAN + "CANDIDATE\tSOURCE\t3\nCURSOR\tRESET\n",
                     SCAN + "CANDIDATE\tGROUP\t01\nCURSOR\tRESET\n",
                     SCAN + "CANDIDATE\tGROUP\t3\nCURSOR\tGROUP\t4\n",
                     SCAN + "".join("CANDIDATE\tGROUP\t" + str(i) + "\n" for i in range(1, 12)) + "CURSOR\tRESET\n"):
            with self.subTest(text=text), self.assertRaises(C.B.BackupError):
                C.parse_scan(text)

    def run_schedule(self, apply_result):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "aegis-triage"
            secrets = root / "secrets"
            secrets.mkdir(parents=True)
            saved = {}
            calls = []

            def status(path, operation, result, **fields):
                saved.clear()
                saved.update(result=result, **fields)
                (secrets / "retention-cleanup-status.json").write_text("synthetic")

            def invoke(config, env, truststore, arguments):
                calls.append(arguments)
                if arguments[0] == "--scan":
                    return SCAN + "CANDIDATE\tGROUP\t7\nCURSOR\tRESET\n"
                self.assertEqual(saved["result"], "RECHECK_REQUIRED")
                if isinstance(apply_result, Exception):
                    raise apply_result
                return apply_result

            config = {"enabled": True, "deployment_root": str(root)}
            with patch.object(C.B, "private", side_effect=lambda path, **kwargs: Path(path)), \
                 patch.object(C, "check_ready", return_value=(root / "env", root / "store")), \
                 patch.object(C, "invoke", side_effect=invoke), patch.object(C.B, "status", side_effect=status), \
                 patch.object(C.B, "read_json", side_effect=lambda path: dict(saved)):
                if isinstance(apply_result, Exception):
                    with self.assertRaises(C.B.BackupError):
                        C.execute(config)
                    self.assertEqual(saved["result"], "RECHECK_REQUIRED")
                    with self.assertRaisesRegex(C.B.BackupError, "OPERATOR_RECONCILIATION_REQUIRED"):
                        C.execute(config)
                    self.assertEqual(len(calls), 2)
                else:
                    self.assertEqual(C.execute(config), "SUCCESS")
                    self.assertIsNone(saved["cursor"])
                    self.assertEqual(calls[1], ["--apply", "--kind", "GROUP", "--id", "7"])

    def test_each_exact_target_is_latched_before_apply_and_known_outcome_advances(self):
        for outcome in ("DELETED", "SKIPPED", "NOOP"):
            with self.subTest(outcome=outcome):
                self.run_schedule("RETENTION_CLEANUP_V1\tkind=GROUP\tid=7\tresult=" + outcome
                                  + "\treason=RETENTION_EXPIRED\tevents=1\trows=3\n")

    def test_lost_apply_ack_latches_and_next_schedule_does_not_retry(self):
        self.run_schedule(C.B.BackupError("PROCESS_FAILED"))

    def test_recheck_latch_is_reread_inside_deployment_lock(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "aegis-triage"
            secrets = root / "secrets"
            secrets.mkdir(parents=True)
            path = secrets / "retention-cleanup-status.json"
            path.write_text("synthetic")
            state = {"result": "SUCCESS", "cursor": None}

            @contextmanager
            def interleaved_lock(target):
                state["result"] = "RECHECK_REQUIRED"
                yield

            with patch.object(C.B, "private", side_effect=lambda path, **kwargs: Path(path)), \
                 patch.object(C.B, "lock", side_effect=interleaved_lock), \
                 patch.object(C.B, "read_json", side_effect=lambda path: dict(state)), \
                 patch.object(C, "invoke") as invoke, patch.object(C, "check_ready") as ready, \
                 self.assertRaisesRegex(C.B.BackupError, "OPERATOR_RECONCILIATION_REQUIRED"):
                C.execute({"enabled": True, "deployment_root": str(root)})
            invoke.assert_not_called()
            ready.assert_not_called()

    def test_container_has_only_cleanup_env_and_public_store_with_fixed_security_caps(self):
        calls = []
        config = {"docker": "/synthetic/docker", "image_id": "sha256:" + "a" * 64}
        with patch.object(C.B, "run", side_effect=lambda arguments, **kwargs: calls.append(arguments) or b"safe"):
            self.assertEqual(C.invoke(config, Path("/synthetic/retention-cleanup.env"),
                                      Path("/synthetic/mysql-truststore.p12"), ["--scan"]), "safe")
        command = calls[0]
        self.assertIn("--read-only", command)
        self.assertIn("10001:10001", command)
        self.assertIn("256m", command)
        self.assertIn("--pids-limit", command)
        self.assertNotIn("--publish", command)
        self.assertEqual(command.count("--mount"), 1)
        self.assertEqual(command.count("--env-file"), 1)
        self.assertTrue(command[command.index("--mount") + 1].endswith("readonly"))
        self.assertNotIn("app-prod.env", " ".join(command))
        self.assertEqual(calls[1][:3], ["/synthetic/docker", "rm", "-f"])
        self.assertEqual(calls[1][-1], command[command.index("--name") + 1])

    def test_readiness_requires_exact_image_and_recent_verified_backup_and_cleanup_only_env(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "aegis-triage"
            secrets = root / "secrets"
            secrets.mkdir(parents=True)
            (secrets / "retention-guard-jars.txt").write_text("a" * 64 + "\n")
            env = secrets / "retention-cleanup.env"
            env.write_text("AEGIS_CLEANUP_DB_URL=jdbc:mysql://mysql:3306/aegis_triage_prod?sslMode=VERIFY_IDENTITY\nAEGIS_CLEANUP_DB_USERNAME=synthetic\n"
                           "AEGIS_CLEANUP_DB_PASSWORD=synthetic\n")
            store = secrets / "mysql-truststore.p12"
            store.write_bytes(b"synthetic public certificate store")
            now = 1800000000
            manifest = {"sha256": "d" * 64, "created_utc": now - 60}
            config = {"enabled": True, "deployment_root": str(root), "docker": "/synthetic/docker",
                      "image_id": "sha256:" + "b" * 64, "app_jar_sha256": "a" * 64,
                      "maintenance_sha256": "a" * 64, "driver_sha256": "a" * 64,
                      "env_file": str(env), "truststore_file": str(store), "truststore_sha256": "a" * 64, "encrypted_root": str(root / "backups"),
                      "verified_v8": {"artifact": "synthetic", "schema_version": 8, "tables": 17,
                                      "business_columns": 201, **manifest}}
            backup_status = {"last_success": now - 30}
            live = config["image_id"] + "|healthy"

            def run(arguments, **kwargs):
                return b"abc123abc123" if arguments[1] == "ps" else live.encode("ascii")

            with patch.object(C.sys, "platform", "darwin"), patch.object(C.time, "time", return_value=now), \
                 patch.object(C.B, "private", side_effect=lambda path, **kwargs: Path(path)), \
                 patch.object(C, "public_store", return_value=store), \
                 patch.object(C, "image_hash", return_value="a" * 64), patch.object(C.B, "run", side_effect=run), \
                 patch.object(C.B, "manifest", return_value=manifest), patch.object(C.B, "artifact"), \
                 patch.object(C.B, "records", return_value=[{**manifest, "created_utc": now - 30}]), \
                 patch.object(C.B, "read_json", side_effect=lambda path: dict(backup_status)):
                self.assertEqual(C.check_ready(config, root), (env, store))
                backup_status["last_success"] = now - 48 * 3600 - 1
                with self.assertRaisesRegex(C.B.BackupError, "BACKUP_NOT_FRESH"):
                    C.check_ready(config, root)
                backup_status["last_success"] = now - 30
                live = "sha256:" + "e" * 64 + "|healthy"
                with self.assertRaisesRegex(C.B.BackupError, "CURRENT_APP_IDENTITY"):
                    C.check_ready(config, root)
                live = config["image_id"] + "|healthy"
                env.write_text(env.read_text() + "AEGIS_OPENAI_API_KEY=forbidden\n")
                with self.assertRaisesRegex(C.B.BackupError, "CLEANUP_ENV_FORMAT"):
                    C.check_ready(config, root)

    @unittest.skipIf(C.os.name == "nt", "POSIX public certificate-store mode contract")
    def test_public_certificate_store_allows_readable_owned_files_but_rejects_writable_or_changed(self):
        with tempfile.TemporaryDirectory() as directory:
            store = Path(directory) / "mysql-truststore.p12"
            store.write_bytes(b"synthetic certificate only")
            digest = C.B.hashlib.sha256(store.read_bytes()).hexdigest()
            store.chmod(0o444)
            self.assertEqual(C.public_store(store, digest), store)
            store.chmod(0o644)
            self.assertEqual(C.public_store(store, digest), store)
            with self.assertRaisesRegex(C.B.BackupError, "TRUSTSTORE_HASH"):
                C.public_store(store, "0" * 64)
            store.chmod(0o666)
            with self.assertRaisesRegex(C.B.BackupError, "TRUSTSTORE_PATH"):
                C.public_store(store, digest)
            store.chmod(0o644)

    def test_readiness_refuses_non_mac_without_external_effects(self):
        with patch.object(C.sys, "platform", "linux"), patch.object(C.B, "run") as run, \
             self.assertRaisesRegex(C.B.BackupError, "MAC_HOST_REQUIRED"):
            C.check_ready({"enabled": True}, Path("/synthetic/aegis-triage"))
        run.assert_not_called()


if __name__ == "__main__":
    unittest.main(verbosity=2)
