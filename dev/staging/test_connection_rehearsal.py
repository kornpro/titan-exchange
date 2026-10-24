"""TLS 거절을 일반 연결 실패로 잘못 판정하지 않고 종료 제한을 지키는지 확인합니다."""
import ssl
import subprocess
import unittest
import urllib.error
from unittest.mock import Mock, patch

from connection_rehearsal import require_tls_rejection, stop_app, wait_health


class ConnectionRehearsalTest(unittest.TestCase):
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
