#!/usr/bin/env python3
"""실제 새 JVM 6개에서 비교합니다. DB·고객 API에는 접근하지 않습니다."""
import csv
import io
import json
import os
import platform
import statistics
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
REPORT = ROOT / "build/reports/rust-comparison"
LIBRARY = ROOT / "native/fee-kernel/target/release" / (
    "libtitan_fee_kernel.dylib" if platform.system() == "Darwin" else
    "titan_fee_kernel.dll" if platform.system() == "Windows" else "libtitan_fee_kernel.so")
JAVA = Path(os.environ["JAVA_HOME"]) / "bin/java"


def run():
    REPORT.mkdir(parents=True, exist_ok=True)
    rows = []
    for collector in ("G1", "Z"):
        for fork in range(1, 4):
            print(f"{collector} / 새 JVM {fork}", flush=True)
            command = [str(JAVA), "-Xms256m", "-Xmx256m", f"-XX:+Use{collector}GC",
                       "--enable-native-access=ALL-UNNAMED", "-cp",
                       str(ROOT / "build/classes/java/rustLab"),
                       "com.titanexchange.rustlab.FeeComparison", str(LIBRARY), str(fork), collector]
            result = subprocess.run(command, cwd=ROOT, text=True, capture_output=True, timeout=180)
            (REPORT / f"{collector}-{fork}.stderr").write_text(result.stderr)
            result.check_returncode()
            (REPORT / f"{collector}-{fork}.csv").write_text(result.stdout)
            rows.extend(csv.DictReader(io.StringIO(result.stdout)))
    summaries = []
    for collector in ("G1", "Z"):
        for mode, batch in sorted({(row["mode"], row["batch"]) for row in rows}):
            group = [r for r in rows if r["gc"] == collector and r["mode"] == mode and r["batch"] == batch]
            summaries.append({
                "gc": collector, "mode": mode, "batch": int(batch),
                "medianNsPerBatch": statistics.median(int(r["wallNs"]) / int(r["calls"]) for r in group),
                "medianBytesPerBatch": statistics.median(int(r["bytes"]) / int(r["calls"]) for r in group),
                "medianCpuNsPerBatch": statistics.median(int(r["cpuNs"]) / int(r["calls"]) for r in group),
                "medianP99BlockMeanNs": statistics.median(float(r["p99BlockMeanNs"]) for r in group),
                "gcCountAcrossForks": sum(int(r["gcCount"]) for r in group),
                "gcMillisAcrossForks": sum(int(r["gcMillis"]) for r in group),
            })
    report = {"platform": platform.platform(), "machine": platform.machine(), "logicalCpus": os.cpu_count(),
              "java": subprocess.check_output([str(JAVA), "-version"], stderr=subprocess.STDOUT, text=True),
              "heapMiB": 256, "forksPerGc": 3, "warmupSecondsPerCase": .5,
              "measurementSecondsLimit": 1, "sampleLimit": 200000, "sampleEveryBlocks": 64, "callsPerSample": 16,
              "rust": subprocess.check_output(["rustc", "-Vv"], text=True),
              "scope": "micro diagnostic; copies and Java validation included; no HTTP/DB",
              "results": summaries}
    (REPORT / "summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
    print(REPORT / "summary.json")


if __name__ == "__main__":
    run()
