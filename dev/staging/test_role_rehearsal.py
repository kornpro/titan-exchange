"""권한 거절 판정이 일반 SQL 오류나 성공을 통과시키지 않는지 확인합니다."""
import json
from pathlib import Path
import tempfile
import subprocess
import unittest

from role_rehearsal import require_permission_denied, verify_jwks_logs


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


class JwksLogTest(unittest.TestCase):
    def events(self):
        result = []
        for index, message in enumerate(("JWKS_FETCH_HTTP_SUCCEEDED status=200 duration_ms=1",
                                        "JWKS_FETCH_FAILED reason=HTTP_STATUS status=503 duration_ms=1",
                                        "JWKS_FETCH_FAILED reason=TRANSPORT_ERROR duration_ms=1")):
            for sequence, text in enumerate(("HTTP_STARTED method=GET dispatch=REQUEST", message,
                                             "HTTP_DISPATCH_FINISHED status=401"), 1):
                result.append({"uuid": str(index), "root_uuid": str(index),
                               "sequence": str(sequence), "message": text})
        return result

    def check(self, events):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "app.log"
            path.write_text("\n".join(json.dumps(event) for event in events))
            return verify_jwks_logs(path)

    def test_linked_logs_pass(self):
        self.assertEqual(self.check(self.events())["fetch_logs"], 3)

    def test_missing_logs_or_wrong_trace_or_sequence_fail(self):
        with self.assertRaises(RuntimeError):
            self.check([])
        for field, value in (("uuid", "unrelated"), ("root_uuid", "wrong"), ("sequence", "4")):
            with self.subTest(field=field):
                events = self.events()
                events[1][field] = value
                with self.assertRaises(RuntimeError):
                    self.check(events)

    def test_failure_must_end_in_401(self):
        events = self.events()
        events[-1]["message"] = "HTTP_DISPATCH_FINISHED status=200"
        with self.assertRaises(RuntimeError):
            self.check(events)


if __name__ == "__main__":
    unittest.main()
