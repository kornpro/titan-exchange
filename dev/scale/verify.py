#!/usr/bin/env python3
"""격리 PostgreSQL에서 용량 도구·공유 예약·인수·일정 HTTP 부하를 검증합니다."""
import os
import subprocess
import time
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def run(*args):
    return subprocess.check_output(
        args, cwd=ROOT, text=True, stderr=subprocess.STDOUT
    ).strip()


name = "titan-scale-check-" + uuid.uuid4().hex[:10]
created = False
try:
    run(
        "docker", "create", "--name", name,
        "--label", "titan.scale.test=" + name,
        "--memory", "512m", "-p", "127.0.0.1::5432",
        "-e", "POSTGRES_USER=titan",
        "-e", "POSTGRES_DB=titan_test",
        "-e", "POSTGRES_PASSWORD=isolated-partner-test",
        "postgres:18.1",
    )
    created = True
    run("docker", "start", name)
    for attempt in range(60):
        try:
            run("docker", "exec", name, "pg_isready", "-U", "titan", "-d", "titan_test")
            break
        except subprocess.CalledProcessError:
            time.sleep(1)
    else:
        raise TimeoutError("시험 DB 준비 시간 초과")

    port = run("docker", "port", name, "5432/tcp").rsplit(":", 1)[1]
    env = os.environ.copy()
    env.update(
        TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
        TEST_DB_USER="titan",
        TEST_DB_PASSWORD="isolated-partner-test",
        # 전체 검사에서도 여러 Spring 컨텍스트가 DB 연결을 무제한 쌓지 않습니다.
        SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE="5",
        SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE="1",
        JAVA_TOOL_OPTIONS=env.get("JAVA_TOOL_OPTIONS", "")
        + " -Dspring.test.context.cache.maxSize=8",
    )
    output = ROOT / "build/reports/scale"
    output.mkdir(parents=True, exist_ok=True)
    commands = [
        ["./gradlew", "test", "bootJar", "--no-daemon"],
        ["./gradlew", "databaseTest", "--tests", "*AdminDatabaseTest.capacityPlanningRequiresCurrentPermissionAndDoesNotChangeMoney",
         "--tests", "*SharedReservationDatabaseTest", "--tests", "*EngineFailoverDatabaseTest", "--no-daemon"],
        ["./gradlew", "fixedRateHttpTradingTest", "--no-daemon"],
    ]
    for index, command in enumerate(commands):
        print("Scale verification step", index + 1, flush=True)
        with (output / ("step-" + str(index + 1) + ".log")).open("w") as log:
            subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=600)
    print("Reports: build/reports/scale and build/reports/fixed-rate-http", flush=True)


finally:
    if created:
        run("docker", "rm", "-f", "-v", name)
