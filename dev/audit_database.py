"""선택한 DB 검사들을 새 PostgreSQL에서 실행하고 결과를 보존합니다.

실행 중인 개발 DB에는 접속하지 않습니다. 이번 실행의 컨테이너만 제거합니다.
"""
import argparse
import json
import os
import shutil
import signal
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET

from environment import ROOT, java_environment

TASKS = ("databaseTest", "sustainedTradingTest", "httpTradingLoadTest",
         "fixedRateHttpTradingTest", "soakTradingTest")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tasks", nargs="+", choices=TASKS)
    args = parser.parse_args()
    token = uuid.uuid4().hex[:12]
    name = "titan-audit-" + token
    output = ROOT / "dev/runtime/full-audit" / token
    output.mkdir(parents=True)
    env = java_environment()

    def command(*arguments):
        return subprocess.check_output(arguments, cwd=ROOT, env=env, text=True,
                                       stderr=subprocess.STDOUT, timeout=90).strip()

    created = False
    results = []
    try:
        command("docker", "create", "--name", name, "--label", "titan.audit=" + token,
                "--memory", "768m", "-p", "127.0.0.1::5432",
                "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
                "-e", "POSTGRES_PASSWORD=isolated-audit-only", "postgres:18.1")
        created = True
        command("docker", "start", name)
        for _ in range(60):
            try:
                command("docker", "exec", name, "pg_isready", "-U", "titan", "-d", "titan_test")
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise RuntimeError("격리 DB 준비 실패")
        port = command("docker", "port", name, "5432/tcp").rsplit(":", 1)[1]
        env.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                   TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-audit-only",
                   SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE="5",
                   SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE="1",
                   JAVA_TOOL_OPTIONS="-Dspring.test.context.cache.maxSize=8")
        for task in args.tasks:
            print("검사 시작:", task, flush=True)
            with (output / (task + ".log")).open("w") as log:
                process = subprocess.Popen(
                    [str(ROOT / "gradlew"), task, "--no-daemon", "--rerun-tasks", "--console=plain"],
                    cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT,
                    start_new_session=True)
                try:
                    exit_code = process.wait(timeout=1200)
                except (subprocess.TimeoutExpired, KeyboardInterrupt):
                    # 이번 실행의 Gradle과 자식 검사 프로세스에만 종료를 요청합니다.
                    os.killpg(process.pid, signal.SIGTERM)
                    try:
                        process.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        os.killpg(process.pid, signal.SIGKILL)
                        process.wait()
                    results.append({"task": task, "status": "INTERRUPTED"})
                    (output / "result.json").write_text(json.dumps(results, indent=2) + "\n")
                    raise
            folder = ROOT / "build/test-results" / task
            reports = [ET.parse(path).getroot() for path in folder.glob("TEST-*.xml")]
            totals = {key: sum(int(report.get(key, 0)) for report in reports)
                      for key in ("tests", "failures", "errors", "skipped")}
            totals.update(task=task, exit=exit_code)
            results.append(totals)
            if folder.exists():
                shutil.copytree(folder, output / task, ignore=shutil.ignore_patterns("binary"))
            (output / "result.json").write_text(json.dumps(results, indent=2) + "\n")
            print(json.dumps(totals), flush=True)
            if exit_code or not totals["tests"]:
                raise RuntimeError(f"{task} 실패. {output} 확인")
    finally:
        if created:
            owner = command("docker", "inspect", "--format", '{{index .Config.Labels "titan.audit"}}', name)
            if owner != token:
                raise RuntimeError("검사 컨테이너 소유권 불일치. 삭제하지 않았습니다.")
            command("docker", "rm", "-f", "-v", name)
        print("결과:", output, flush=True)


if __name__ == "__main__":
    main()
