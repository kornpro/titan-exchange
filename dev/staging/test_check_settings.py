"""가짜 설정만 사용합니다. 실제 자격 정보·DB·외부 서버를 읽지 않습니다."""
import json
import subprocess
import sys
import unittest
from pathlib import Path

from check_settings import FLAGS, check_settings


def settings():
    env = {name: "false" for name in FLAGS}
    env.update(DB_URL="jdbc:postgresql://db.example.invalid/titan?sslmode=verify-full",
               DB_USER="fixture-user", DB_PASSWORD="fixture-password",
               SERVER_ADDRESS="127.0.0.1", SERVER_PORT="8080")
    return env


class SettingsTest(unittest.TestCase):
    def errors(self, env):
        return {item["setting"] for item in check_settings(env)["errors"]}

    def test_disabled_services_pass_without_claiming_connection(self):
        result = check_settings(settings())
        self.assertEqual("PASS", result["settings_status"])
        self.assertEqual("NOT_TESTED", result["connection_status"])
        self.assertEqual("NOT_ASSESSED", result["deployment_approval"])

    def test_missing_and_placeholder_values_fail(self):
        env = settings()
        del env["DB_PASSWORD"]
        env["DB_USER"] = "미정"
        env["SERVER_PORT"] = ""
        self.assertEqual({"DB_PASSWORD", "DB_USER", "SERVER_PORT"}, self.errors(env))

    def test_flags_must_be_explicit_and_simulators_disabled(self):
        for value in (None, "TRUE", "yes", "1", ""):
            with self.subTest(value=value):
                env = settings()
                if value is None:
                    del env["ADMIN_ENABLED"]
                else:
                    env["ADMIN_ENABLED"] = value
                self.assertIn("ADMIN_ENABLED", self.errors(env))
        for flag in ("DEPOSIT_SIMULATOR_ENABLED", "WITHDRAWAL_SIMULATOR_ENABLED"):
            env = settings()
            env[flag] = "true"
            self.assertIn(flag, self.errors(env))

    def test_enabled_services_require_their_dependencies(self):
        cases = {
            "CUSTOMER_API_ENABLED": {"JWT_ISSUER", "JWT_JWK_SET_URI", "JWT_AUDIENCE"},
            "ADMIN_ENABLED": {"ADMIN_OIDC_ISSUER", "ADMIN_OIDC_CLIENT_ID", "ADMIN_OIDC_CLIENT_SECRET"},
            "TRADING_ENGINE_ENABLED": {"TITAN_TRADING_FEE_ACCOUNT_ID"},
            "OUTBOX_ENABLED": {"OUTBOX_ORDER_RESULT_URL", "OUTBOX_BEARER_TOKEN"},
            "OPERATIONAL_ALERTS_ENABLED": {"OPERATIONAL_ALERTS_URL", "OPERATIONAL_ALERTS_BEARER_TOKEN"},
        }
        for flag, expected in cases.items():
            with self.subTest(flag=flag):
                env = settings()
                env[flag] = "true"
                self.assertEqual(expected, self.errors(env))

    def test_all_real_features_with_synthetic_values_pass(self):
        env = settings()
        for flag in FLAGS:
            if "SIMULATOR" not in flag:
                env[flag] = "true"
        env.update(JWT_ISSUER="https://auth.example.invalid/realm",
                   JWT_JWK_SET_URI="https://auth.example.invalid/keys?v=1",
                   JWT_AUDIENCE="fixture", ADMIN_OIDC_ISSUER="https://auth.example.invalid/realm",
                   ADMIN_OIDC_CLIENT_ID="fixture", ADMIN_OIDC_CLIENT_SECRET="fixture-secret",
                   TITAN_TRADING_FEE_ACCOUNT_ID="10000000-0000-0000-0000-000000000001",
                   OUTBOX_ORDER_RESULT_URL="https://receiver.example.invalid/orders",
                   OUTBOX_BEARER_TOKEN="fixture-token",
                   OPERATIONAL_ALERTS_URL="https://receiver.example.invalid/alerts",
                   OPERATIONAL_ALERTS_BEARER_TOKEN="fixture-token")
        self.assertEqual(set(), self.errors(env))

    def test_invalid_https_and_issuer_query_fail_without_leaking(self):
        for url in ("http://host", "https://", "https://user:secret@host", "https://host#secret",
                    "https://host:0", "https://host:65536", "https://host:", "https://[broken",
                    "https://host/path?secret", "https://host/ secret", "https://host/%zz",
                    "https://%20host", "https://-host", "https://host..invalid"):
            with self.subTest(url=url):
                env = settings()
                env.update(CUSTOMER_API_ENABLED="true", JWT_ISSUER=url,
                           JWT_JWK_SET_URI="https://auth.example.invalid/keys", JWT_AUDIENCE="fixture")
                self.assertIn("JWT_ISSUER", self.errors(env))
                self.assertNotIn(url, json.dumps(check_settings(env)))

    def test_database_requires_supported_tls_url(self):
        for url in ("jdbc:postgresql://host/db", "jdbc:postgresql://host/db?sslmode=require",
                    "jdbc:postgresql://host/db?sslmode=verify-full&sslmode=disable",
                    "jdbc:postgresql://host/db?sslmode=verify-full&password=secret",
                    "jdbc:postgresql://a,b/db?sslmode=verify-full",
                    "jdbc:postgresql://host/?sslmode=verify-full",
                    "jdbc:postgresql://user:secret@host/db?sslmode=verify-full"):
            with self.subTest(url=url):
                env = settings()
                env["DB_URL"] = url
                self.assertIn("DB_URL", self.errors(env))
        env = settings()
        env["DB_URL"] = "jdbc:postgresql://[::1]:5432/db?sslmode=verify-full&sslrootcert=/test/ca.pem"
        self.assertEqual(set(), self.errors(env))

    def test_numbers_and_uuid_fail_clearly(self):
        env = settings()
        env.update(TRADING_ENGINE_ENABLED="true", TITAN_TRADING_FEE_ACCOUNT_ID="invalid",
                   TRADING_QUEUE_CAPACITY="0", TRADING_RESPONSE_WAIT_MILLIS="-1",
                   RECONCILIATION_ENABLED="true", RECONCILIATION_INTERVAL_SECONDS="59",
                   RECONCILIATION_ITEMS_PER_TICK="1001", SERVER_PORT="65536")
        self.assertEqual({"TITAN_TRADING_FEE_ACCOUNT_ID", "TRADING_QUEUE_CAPACITY",
                          "TRADING_RESPONSE_WAIT_MILLIS", "RECONCILIATION_INTERVAL_SECONDS",
                          "RECONCILIATION_ITEMS_PER_TICK", "SERVER_PORT"}, self.errors(env))

    def test_worker_and_alert_limits(self):
        env = settings()
        env.update(OUTBOX_ENABLED="true", OUTBOX_ORDER_RESULT_URL="https://receiver.example.invalid",
                   OUTBOX_BEARER_TOKEN="fixture", OUTBOX_WORKERS="9",
                   OPERATIONAL_ALERTS_ENABLED="true", OPERATIONAL_ALERTS_URL="https://receiver.example.invalid",
                   OPERATIONAL_ALERTS_BEARER_TOKEN="fixture", RECONCILIATION_STALE_SECONDS="59")
        self.assertEqual({"OUTBOX_WORKERS", "RECONCILIATION_STALE_SECONDS"}, self.errors(env))
        env.update(OUTBOX_WORKERS="8", RECONCILIATION_STALE_SECONDS="60")
        self.assertEqual(set(), self.errors(env))

    def test_unsupported_override_name_and_value_are_not_printed(self):
        env = settings()
        env["SPRING_SECRET_MARKER"] = "sensitive-marker"
        result = check_settings(env)
        self.assertIn("CONFIGURATION_SOURCE", self.errors(env))
        self.assertNotIn("SPRING_SECRET_MARKER", json.dumps(result))
        self.assertNotIn("sensitive-marker", json.dumps(result))

    def test_cli_exit_codes_and_no_secret_echo(self):
        script = str(Path(__file__).with_name("check_settings.py"))
        env = settings()
        env["DB_PASSWORD"] = "NEVER-PRINT-THIS-PASSWORD"
        env["UNRELATED_TOKEN"] = "NEVER-PRINT-THIS-TOKEN"
        for fail in (False, True):
            with self.subTest(fail=fail):
                if fail:
                    env["DB_URL"] = "jdbc:postgresql://[NEVER-PRINT-THIS-URL"
                run = subprocess.run([sys.executable, script], env=env, capture_output=True, text=True)
                self.assertEqual(1 if fail else 0, run.returncode)
                self.assertNotIn("NEVER-PRINT", run.stdout + run.stderr)
                self.assertEqual("FAIL" if fail else "PASS", json.loads(run.stdout)["settings_status"])
        run = subprocess.run([sys.executable, script, "NEVER-PRINT-ARG"],
                             env=env, capture_output=True, text=True)
        self.assertEqual(2, run.returncode)
        self.assertNotIn("NEVER-PRINT", run.stdout + run.stderr)


if __name__ == "__main__":
    unittest.main()
