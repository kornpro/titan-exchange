"""구성 선택·비밀 보존·실행 계획의 회귀 검사. 실제 서비스 검증과 구분합니다."""
import argparse
import contextlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import environment


class EnvironmentTest(unittest.TestCase):
    def manager(self, command="up", profile="base", extra="", dry=False):
        args = argparse.Namespace(command=command, profile=profile,
                                  with_features=extra, dry_run=dry)
        with patch.object(environment, "java_environment", return_value={}):
            return environment.Environment(args)

    def test_analytics_requires_kafka(self):
        self.assertEqual({"analytics", "kafka"}, environment.selected_features("base", "analytics"))
        with self.assertRaises(ValueError):
            environment.selected_features("base", "typo")

    def test_secrets_are_preserved_and_base_disables_capture(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, "RUNTIME", Path(folder)):
            first = self.manager(profile="full")
            first.configure()
            second = self.manager(profile="full")
            second.configure()
            self.assertEqual(first.env, second.env)
            self.assertEqual(0o600, (Path(folder) / "environment-secrets.json").stat().st_mode & 0o777)
            base = self.manager()
            base.configure()
            self.assertEqual("false", base.env["TITAN_CAPTURE_ANALYTICS"])

    def test_status_does_not_create_password(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, "RUNTIME", Path(folder)):
            self.manager(command="status", profile="full").configure()
            self.assertFalse((Path(folder) / "environment-secrets.json").exists())

    def test_existing_password_can_be_adopted_on_first_setup(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, "RUNTIME", Path(folder)):
            manager = self.manager(profile="full")
            manager.env["ANALYTICS_PASSWORD"] = "existing-local-password"
            manager.configure()
            saved = json.loads((Path(folder) / "environment-secrets.json").read_text())
            self.assertEqual("existing-local-password", saved["ANALYTICS_PASSWORD"])

    def test_java_25_is_selected_without_changing_global_environment(self):
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            jdk = home / ".gradle/jdks/test/Contents/Home"
            (jdk / "bin").mkdir(parents=True)
            (jdk / "bin/java").touch()
            (jdk / "release").write_text('JAVA_VERSION="25.0.3"\n')
            with patch.object(environment.Path, "home", return_value=home), \
                    patch.dict(environment.os.environ, {"JAVA_HOME": "/old-java-17"}), \
                    patch.object(environment.sys, "platform", "linux"):
                result = environment.java_environment()
                self.assertEqual(str(jdk), result["JAVA_HOME"])
                self.assertEqual("/old-java-17", environment.os.environ["JAVA_HOME"])

    def test_local_configuration_does_not_inherit_remote_endpoints(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, "RUNTIME", Path(folder)):
            manager = self.manager(profile="full")
            manager.env["ANALYTICS_KAFKA"] = "remote:9092"
            manager.configure()
            self.assertEqual("127.0.0.1:19092", manager.env["ANALYTICS_KAFKA"])

    def test_dry_run_has_workers_and_no_mutations(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, "RUNTIME", Path(folder)), \
                patch.object(environment.subprocess, "run") as run, contextlib.redirect_stdout(io.StringIO()) as output:
            manager = self.manager(profile="full", dry=True)
            manager.configure()
            manager.up()
            run.assert_not_called()
            self.assertEqual([], list(Path(folder).iterdir()))
            self.assertIn("analytics-example streams", output.getvalue())
            self.assertIn("analytics-example sink", output.getvalue())
            self.assertIn("observability/start.sh", output.getvalue())

class BackgroundEnvironmentTest(unittest.TestCase):
    manager = EnvironmentTest.manager
    def test_detached_supervisor_keeps_lock_after_start_command_returns(self):
        import fcntl
        import os
        import signal
        import subprocess
        import sys
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            runtime = root / 'dev/runtime'
            runtime.mkdir(parents=True)
            # 작은 감독 프로세스로 실제 세션/입출력/잠금 상속을 검사합니다.
            (root / 'dev/environment.py').write_text('''
import json, os, signal, sys, time
from pathlib import Path
fd = int(sys.argv[sys.argv.index('--supervisor-fd') + 1])
with os.fdopen(fd, 'a'):
    Path(os.environ['TITAN_READY_FILE']).write_text(json.dumps({
        'pid': os.getpid(), 'session': os.getsid(0), 'stdin': sys.stdin.read()}))
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    while True: time.sleep(0.1)
''')
            process = None
            real_popen = subprocess.Popen
            def capture(*args, **kwargs):
                nonlocal process
                process = real_popen(*args, **kwargs)
                return process
            with patch.object(environment, 'ROOT', root), \
                    patch.object(environment, 'RUNTIME', runtime), \
                    patch.object(environment.subprocess, 'Popen', side_effect=capture):
                manager = self.manager()
                manager.env = os.environ.copy()
                try:
                    with (runtime / 'environment.lock').open('a') as lock:
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                        manager.start_background(lock)
                    ready = json.loads((runtime / 'environment.ready').read_text())
                    self.assertEqual(ready['pid'], ready['session'])
                    self.assertNotEqual(os.getsid(0), ready['session'])
                    self.assertEqual('', ready['stdin'])
                    self.assertIsNone(process.poll())
                    with (runtime / 'environment.lock').open('a') as duplicate:
                        with self.assertRaises(BlockingIOError):
                            fcntl.flock(duplicate, fcntl.LOCK_EX | fcntl.LOCK_NB)
                finally:
                    if process is not None:
                        process.terminate()
                        process.wait(timeout=5)
                with (runtime / 'environment.lock').open('a') as released:
                    fcntl.flock(released, fcntl.LOCK_EX | fcntl.LOCK_NB)

    def test_failed_supervisor_is_not_reported_ready(self):
        from unittest.mock import Mock
        with tempfile.TemporaryDirectory() as folder, patch.object(environment, 'RUNTIME', Path(folder)):
            manager = self.manager()
            failed = Mock()
            failed.poll.return_value = 1
            with (Path(folder) / 'environment.lock').open('a') as lock, \
                    patch.object(environment.subprocess, 'Popen', return_value=failed):
                with self.assertRaisesRegex(ValueError, '시작 실패'):
                    manager.start_background(lock)


if __name__ == "__main__":
    unittest.main()
