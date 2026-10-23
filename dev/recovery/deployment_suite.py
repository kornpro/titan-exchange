#!/usr/bin/env python3
"""세 가지 배포 리허설을 순차 실행합니다. 시험 통과는 운영 배포 승인이 아닙니다."""
import contextlib
import json
from pathlib import Path
import uuid

import deployment_rehearsal as rehearsal

CASES = [
    ("same-schema", [], "same-schema-V20", "PASS", (4, 3, 4)),
    ("nullable-column", ["--expand-schema"], "test-expanded-V21", "PASS", (4, 3, 4)),
    ("incompatible-constraint", ["--incompatible-schema"], "test-incompatible-V21",
     "PASS_EXPECTED_REJECTION", (2, 1, 2)),
]


def validate(result, case, old_commit, new_commit):
    name, _, mode, expected, counts = case
    if result.get("status") != expected or result.get("schema_mode") != mode:
        raise ValueError("예상한 시험 결과 또는 모드가 아닙니다: " + name)
    if (result.get("old_commit"), result.get("new_commit")) != (old_commit, new_commit):
        raise ValueError("실행 도중 검증 대상 커밋이 달라졌습니다.")
    if tuple(result.get(key) for key in ("commands", "trades", "outbox")) != counts:
        raise ValueError("최종 금융 집계가 예상과 다릅니다: " + name)
    epochs = result.get("epochs", [])
    if len(epochs) != 3 or not all(type(value) is int for value in epochs):
        raise ValueError("소유권 세대 증거가 없습니다.")
    if not epochs[0] < epochs[1] < epochs[2]:
        raise ValueError("소유권 세대가 증가하지 않았습니다.")
    if expected == "PASS_EXPECTED_REJECTION":
        if result.get("compatibility") != "INCOMPATIBLE":
            raise ValueError("부정 시험을 호환 가능으로 표시할 수 없습니다.")
        return "INCOMPATIBLE"
    if result.get("compatibility") == "INCOMPATIBLE":
        raise ValueError("정상 시험이 비호환으로 기록됐습니다.")
    return "OBSERVED_FOR_THIS_SCENARIO"


def execute(output, old_commit, new_commit, run_case):
    report = {"checks_status": "RUNNING", "deployment_approval": "NOT_ASSESSED",
              "old_commit": old_commit, "new_commit": new_commit,
              "cases": [{"name": case[0], "test_status": "NOT_RUN"} for case in CASES]}
    try:
        for case, entry in zip(CASES, report["cases"]):
            entry["test_status"] = "RUNNING"
            evidence = run_case(case)
            entry["evidence"] = str(evidence)
            result = json.loads((evidence / "result.json").read_text())
            entry["compatibility"] = validate(result, case, old_commit, new_commit)
            entry["result_status"] = result["status"]
            entry["test_status"] = "PASS"
        report["checks_status"] = "PASS"
    except BaseException as error:
        report["checks_status"] = "FAILED"
        report["error_type"] = type(error).__name__
        for entry in report["cases"]:
            if entry["test_status"] == "RUNNING":
                entry["test_status"] = "FAILED"
        raise
    finally:
        (output / "summary.json").write_text(json.dumps(report, indent=2) + "\n")
        lines = ["Titan Exchange deployment rehearsal suite",
                 "checks_status=" + report["checks_status"],
                 "deployment_approval=NOT_ASSESSED"]
        for entry in report["cases"]:
            lines.append(entry["name"] + ": test=" + entry["test_status"]
                         + ", compatibility=" + entry.get("compatibility", "NOT_ASSESSED"))
        (output / "summary.txt").write_text("\n".join(lines) + "\n")
    return report


def main():
    output = rehearsal.ROOT / "dev/runtime/recovery" / ("titan-suite-" + uuid.uuid4().hex)
    output.mkdir(parents=True)
    old = rehearsal.run(["git", "rev-parse", rehearsal.OLD_REF + "^{commit}"], cwd=rehearsal.ROOT)
    new = rehearsal.run(["git", "rev-parse", "HEAD"], cwd=rehearsal.ROOT)

    def run_case(case):
        print("Running:", case[0], flush=True)
        with (output / (case[0] + ".log")).open("w") as log:
            with contextlib.redirect_stdout(log), contextlib.redirect_stderr(log):
                return rehearsal.main(case[1])

    try:
        execute(output, old, new, run_case)
    finally:
        print("Suite evidence:", output, flush=True)
    print("PASS: all three expected outcomes verified; deployment approval NOT_ASSESSED")


if __name__ == "__main__":
    main()
