"""TLS 거절을 일반 연결 실패로 잘못 판정하지 않고 종료 제한을 지키는지 확인합니다."""
import ssl
import subprocess
import unittest
import urllib.error
from unittest.mock import Mock, patch

from connection_rehearsal import require_tls_rejection, stop_app, wait_health, verify_jdbc_rejection


class ConnectionRehearsalTest(unittest.TestCase):
    def test_jdbc_rejection_requires_the_specific_driver_cause(self):
        cases = {
            "untrusted-ca": "sun.security.provider.certpath.SunCertPathBuilderException: test",
            "wrong-hostname": "호스트 이름 확인 실패\n at org.postgresql.ssl.MakeSSL.verifyPeerName",
        }
        for reason, marker in cases.items():
            with self.subTest(reason=reason):
                log = "org.postgresql.util.PSQLException: " + marker
                result = verify_jdbc_rejection(1, log, reason)
                self.assertTrue(result["jdbc_tls_cause_verified"])
                self.assertNotIn(marker, str(result))
                for code in (0, -9, -15):
                    with self.assertRaises(RuntimeError):
                        verify_jdbc_rejection(code, log, reason)

    def test_unrelated_startup_failures_do_not_pass_as_jdbc_tls(self):
        for log in ("", "port already in use", "org.postgresql.util.PSQLException: password failed",
                    "org.postgresql.util.PSQLException: connection refused",
                    "org.postgresql.util.PSQLException: root certificate file not found",
                    "sun.security.provider.certpath.SunCertPathBuilderException"):
            for reason in ("untrusted-ca", "wrong-hostname"):
                with self.subTest(reason=reason, log=log):
                    with self.assertRaises(RuntimeError):
                        verify_jdbc_rejection(1, log, reason)

    def test_jdbc_ca_failure_is_not_hostname_failure(self):
        log = ("org.postgresql.util.PSQLException: "
               "sun.security.provider.certpath.SunCertPathBuilderException")
        with self.assertRaises(RuntimeError):
            verify_jdbc_rejection(1, log, "wrong-hostname")

    def test_only_certificate_verification_failure_is_expected_rejection(self):
        with patch("connection_rehearsal.health", side_effect=urllib.error.URLError(
                ssl.SSLCertVerificationError("test-only"))):
            require_tls_rejection("https://localhost", None)
        for error in (urllib.error.URLError(ConnectionRefusedError()),
                      urllib.error.URLError(TimeoutError())):
            with self.subTest(error=type(error.reason).__name__):
                with patch("connection_rehearsal.health", side_effect=error):
                    with self.assertRaises(RuntimeError):
                        require_tls_rejection("https://localhost", None)

    def test_successful_https_is_not_a_negative_test_pass(self):
        with patch("connection_rehearsal.health", return_value=(200, {"status": "UP"})):
            with self.assertRaises(RuntimeError):
                require_tls_rejection("https://localhost", None)

    def test_dead_process_cannot_be_ready(self):
        process = Mock()
        process.poll.return_value = 1
        with self.assertRaises(RuntimeError):
            wait_health(process, "https://localhost", None, (200, {"status": "UP"}))

    def test_forced_cleanup_is_not_reported_as_graceful_success(self):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = [subprocess.TimeoutExpired("synthetic", 45), 0]
        with self.assertRaises(RuntimeError):
            stop_app(process)
        process.terminate.assert_called_once()
        process.kill.assert_called_once()
        self.assertEqual(2, process.wait.call_count)


if __name__ == "__main__":
    unittest.main()
