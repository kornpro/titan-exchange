import json
from pathlib import Path
import tempfile
import unittest

from deployment_suite import CASES, execute, validate


def result(case):
    return {"status": case[3], "schema_mode": case[2], "old_commit": "old",
            "new_commit": "new", "epochs": [2, 3, 4],
            "commands": case[4][0], "trades": case[4][1], "outbox": case[4][2],
            "compatibility": "INCOMPATIBLE" if case[3] == "PASS_EXPECTED_REJECTION" else "NOT_ASSESSED"}


class DeploymentSuiteTest(unittest.TestCase):
    def test_all_expected_outcomes_keep_negative_case_incompatible(self):
        for case in CASES:
            expected = "INCOMPATIBLE" if case == CASES[2] else "OBSERVED_FOR_THIS_SCENARIO"
            self.assertEqual(expected, validate(result(case), case, "old", "new"))

    def test_negative_unexpected_success_is_rejected(self):
        value = result(CASES[2])
        value["status"] = "PASS"
        with self.assertRaises(ValueError):
            validate(value, CASES[2], "old", "new")

    def test_incomplete_or_changed_evidence_is_rejected(self):
        for field, wrong in [("new_commit", "other"), ("trades", 99),
                             ("epochs", []), ("epochs", [2, 2, 3]),
                             ("schema_mode", "other"), ("status", "FAILED")]:
            with self.subTest(field=field, wrong=wrong):
                value = result(CASES[0])
                value[field] = wrong
                with self.assertRaises(ValueError):
                    validate(value, CASES[0], "old", "new")

    def test_failure_stops_remaining_cases_and_writes_failed_summary(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            calls = []

            def fail(case):
                calls.append(case[0])
                raise RuntimeError("expected")

            with self.assertRaises(RuntimeError):
                execute(output, "old", "new", fail)
            report = json.loads((output / "summary.json").read_text())
            self.assertEqual("FAILED", report["checks_status"])
            self.assertEqual(["FAILED", "NOT_RUN", "NOT_RUN"], [c["test_status"] for c in report["cases"]])
            self.assertEqual(1, len(calls))
            self.assertEqual("NOT_ASSESSED", report["deployment_approval"])

    def test_complete_summary_is_not_deployment_approval(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)

            def succeed(case):
                evidence = output / case[0]
                evidence.mkdir()
                (evidence / "result.json").write_text(json.dumps(result(case)))
                return evidence

            report = execute(output, "old", "new", succeed)
            self.assertEqual("PASS", report["checks_status"])
            self.assertEqual("NOT_ASSESSED", report["deployment_approval"])
            self.assertEqual("INCOMPATIBLE", report["cases"][2]["compatibility"])


if __name__ == "__main__":
    unittest.main()
