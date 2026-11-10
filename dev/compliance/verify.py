#!/usr/bin/env python3
"""전용 PostgreSQL에서 모의 심사와 관리자 보안 검증을 실행합니다."""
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


name = "titan-compliance-check-" + uuid.uuid4().hex[:10]
created = False
try:
    run(
        "docker", "create", "--name", name,
        "--label", "titan.compliance.test=" + name,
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
    selected_tests = ["--tests", "*ComplianceDatabaseTest", "--tests", "*AdminDatabaseTest.compliancePagesProtectEvidenceAndRequireSeparateReviewer"]
    subprocess.run(
        ["./gradlew", "databaseTest", *selected_tests, "--no-daemon"],
        cwd=ROOT, env=env, check=True,
    )
finally:
    if created:
        run("docker", "rm", "-f", "-v", name)
