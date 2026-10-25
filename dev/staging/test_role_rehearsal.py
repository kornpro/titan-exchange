"""권한 거절 판정이 일반 SQL 오류나 성공을 통과시키지 않는지 확인합니다."""
import subprocess
import unittest

from role_rehearsal import require_permission_denied


class RoleRehearsalTest(unittest.TestCase):
    def test_permission_sqlstate_is_required(self):
        require_permission_denied(subprocess.CompletedProcess([], 3, "", "ERROR: 42501: permission denied"))

    def test_other_sql_errors_are_not_permission_test_success(self):
        for error in ("ERROR: 42P01: missing table", "ERROR: 42601: syntax error", "connection refused", ""):
            with self.subTest(error=error):
                with self.assertRaises(RuntimeError):
                    require_permission_denied(subprocess.CompletedProcess([], 3, "", error))

    def test_success_is_not_permission_rejection(self):
        with self.assertRaises(RuntimeError):
            require_permission_denied(subprocess.CompletedProcess([], 0, "", "42501"))


if __name__ == "__main__":
    unittest.main()
