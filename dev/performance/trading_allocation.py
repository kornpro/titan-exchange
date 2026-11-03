#!/usr/bin/env python3
"""격리 PostgreSQL에서 HTTP 거래 부하와 JFR 할당 표본을 기록합니다."""
import os
from pathlib import Path
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]


def run(*args):
    try:
        return subprocess.check_output(args, cwd=ROOT, text=True, stderr=subprocess.STDOUT).strip()
    except subprocess.CalledProcessError as error:
        raise RuntimeError(error.output.strip()) from error


def main():
    name = f"titan-allocation-check-{uuid.uuid4().hex[:12]}"
    output = ROOT / "dev/runtime/trading-allocation"
    output.mkdir(parents=True, exist_ok=True)
    created = False
    try:
        run("docker", "create", "--name", name, "--memory", "512m", "--cpus", "2",
            "-p", "127.0.0.1::5432", "-e", "POSTGRES_USER=titan",
            "-e", "POSTGRES_DB=titan_test", "-e", "POSTGRES_PASSWORD=isolated-test-only",
            "postgres:18.1")
        created = True
        print(f"Temporary database: {name}", flush=True)
        run("docker", "start", name)
        for _ in range(60):
            try:
                run("docker", "exec", name, "pg_isready", "-U", "titan", "-d", "titan_test")
                break
            except RuntimeError:
                time.sleep(1)
        else:
            raise TimeoutError("PostgreSQL 시작 실패")
        port = run("docker", "port", name, "5432/tcp").rsplit(":", 1)[1]
        env = os.environ.copy()
        env.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                   TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only")
        with (output / "database.log").open("w") as log:
            subprocess.run([str(ROOT / "gradlew"), "httpTradingLoadTest",
                            "-PprofileAllocations=true", "--console=plain"],
                           cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT,
                           check=True, timeout=300)
        print("Report: build/reports/trading-allocation/allocation.json", flush=True)
    finally:
        if created:
            subprocess.run(["docker", "rm", "-f", "-v", name],
                           stdout=subprocess.DEVNULL, check=True)


if __name__ == "__main__":
    main()
