"""새 PC 안내의 비밀 표시 경계와 설치 없는 계획 실행을 확인합니다."""
import contextlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import accounts

ROOT = Path(__file__).resolve().parent.parent


class StartupTest(unittest.TestCase):
    def test_plan_works_without_python_docker_or_homebrew(self):
        result = subprocess.run(["/bin/bash", str(ROOT / "dev/setup.sh"), "--plan"],
                                env={"PATH": "/usr/bin:/bin"}, capture_output=True, text=True)
        self.assertEqual(0, result.returncode)
        self.assertIn("계획:", result.stdout)
        self.assertIn("JDK 25", result.stdout)

    def test_invalid_arguments_do_not_start_installation(self):
        for args in (["--profile"], ["--profile", "production"], ["--ide"], ["--unknown"]):
            result = subprocess.run(["/bin/bash", str(ROOT / "dev/setup.sh"), *args],
                                    capture_output=True, text=True)
            self.assertEqual(2, result.returncode)

    def test_default_account_listing_does_not_print_secrets(self):
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory) / "accounts.py"
            (script.parent / "runtime").mkdir()
            (script.parent / "runtime/access.json").write_text(json.dumps({
                "buyer": "TEST-BUYER-SECRET", "database": "TEST-DB-SECRET"}))
            with patch.object(accounts, "__file__", str(script)), \
                 patch("sys.argv", ["accounts.py"]), contextlib.redirect_stdout(io.StringIO()) as out:
                accounts.main()
            self.assertIn("operator", out.getvalue())
            self.assertNotIn("TEST-", out.getvalue())

    def test_password_cannot_be_redirected(self):
        with patch("sys.argv", ["accounts.py", "--user", "buyer", "--password"]), \
             contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as error:
                accounts.main()
            self.assertEqual(2, error.exception.code)

    def test_only_selected_mock_password_is_shown_in_terminal(self):
        class Terminal(io.StringIO):
            def isatty(self): return True
        with tempfile.TemporaryDirectory() as directory:
            script = Path(directory) / "accounts.py"
            (script.parent / "runtime").mkdir()
            (script.parent / "runtime/access.json").write_text(json.dumps({
                "buyer": "TEST-BUYER-SECRET", "database": "TEST-DB-SECRET"}))
            with patch.object(accounts, "__file__", str(script)), \
                 patch("sys.argv", ["accounts.py", "--user", "buyer", "--password"]), \
                 contextlib.redirect_stdout(Terminal()) as out:
                accounts.main()
            self.assertIn("TEST-BUYER-SECRET", out.getvalue())
            self.assertNotIn("TEST-DB-SECRET", out.getvalue())


if __name__ == "__main__": unittest.main()
