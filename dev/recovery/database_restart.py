#!/usr/bin/env python3
"""직접 만든 임시 PostgreSQL만 강제 종료하고 같은 데이터로 재시작합니다."""
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
IMAGE = "postgres:18.1"


def run(arguments):
    return subprocess.run(arguments, check=True, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, timeout=90).stdout.strip()


def main():
    docker = shutil.which("docker")
    if not docker:
        raise RuntimeError("실행 중인 Docker가 필요합니다.")
    token = uuid.uuid4().hex
    name = "titan-db-restart-" + token
    output = ROOT / "dev/runtime/recovery" / name
    output.mkdir(parents=True)
    process = None
    created = False
    def interrupted(*_):
        raise KeyboardInterrupt()

    signal.signal(signal.SIGTERM, interrupted)

    def owned():
        actual = run([docker, "inspect", "--format", '{{index .Config.Labels "titan.restart-test"}}', name])
        if actual != token:
            raise RuntimeError("현재 실행이 만든 컨테이너가 아닙니다.")

    def ready():
        for _ in range(60):
            try:
                run([docker, "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "titan", "-d", "titan_test"])
                return
            except subprocess.CalledProcessError:
                time.sleep(1)
        raise TimeoutError("테스트 DB 시작 시간 초과")

    def wait_marker(marker):
        deadline = time.monotonic() + 150
        while time.monotonic() < deadline:
            if (output / marker).exists():
                return
            if process.poll() is not None:
                raise RuntimeError("테스트가 먼저 종료됐습니다. gradle.log를 확인하세요.")
            time.sleep(0.1)
        raise TimeoutError("테스트 대기 시간 초과: " + marker)

    try:
        print("임시 DB 생성: " + name, flush=True)
        # 기존 컨테이너 이름·DB 주소·볼륨을 입력받지 않습니다.
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        # 자동 포트 매핑은 재시작 때 바뀔 수 있으므로 이번 실행의 포트를 명시합니다.
        run([docker, "create", "--name", name, "--label", "titan.restart-test=" + token,
             "--memory", "512m", "--cpus", "2", "-p", f"127.0.0.1:{port}:5432",
             "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
             "-e", "POSTGRES_PASSWORD=isolated-test-only", IMAGE])
        created = True
        run([docker, "start", name])
        ready()
        environment = os.environ.copy()
        environment.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                           TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only",
                           TITAN_RESTART_DIRECTORY=str(output))
        with (output / "gradle.log").open("w") as log:
            process = subprocess.Popen([str(ROOT / "gradlew"), "databaseRestartTest", "--no-daemon"],
                                       cwd=ROOT, env=environment, stdout=log, stderr=subprocess.STDOUT,
                                       start_new_session=True)
            wait_marker("before-commit")
            owned()
            run([docker, "kill", "--signal", "KILL", name])
            if run([docker, "inspect", "--format", "{{.State.Running}}", name]) != "false":
                raise RuntimeError("테스트 DB 종료를 확인하지 못했습니다.")
            print("정산 커밋 직전 DB 강제 종료 확인", flush=True)
            (output / "database-stopped").touch()
            wait_marker("engine-failed")
            owned()
            run([docker, "start", name])
            ready()
            (output / "database-ready").touch()
            print("같은 저장소로 DB 재시작 완료, 거래 복구 검증", flush=True)
            if process.wait(timeout=150) != 0:
                raise RuntimeError("복구 검증 실패: " + str(output / "gradle.log"))
        report = ET.parse(ROOT / "build/test-results/databaseRestartTest/TEST-com.titanexchange.trading.DatabaseServerRestartTest.xml").getroot()
        if (report.get("tests") != "1" or any(int(report.get(key, "0")) != 0
                                               for key in ("failures", "errors", "skipped"))):
            raise RuntimeError("DB 재시작 테스트 1개의 성공을 확인하지 못했습니다.")
        (output / "result.json").write_text(json.dumps({"image": IMAGE, "container": name,
            "signal": "SIGKILL", "result": "passed"}, indent=2) + "\n")
        print("DB 서버 중단·재시작 검증 통과: " + str(output), flush=True)
    finally:
        if process is not None and process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=20)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait(timeout=10)
        if created:
            owned()
            logs = subprocess.run([docker, "logs", name], text=True, capture_output=True, timeout=20)
            (output / "postgres.log").write_text(logs.stdout + logs.stderr)
            run([docker, "rm", "-f", "-v", name])


if __name__ == "__main__":
    main()
