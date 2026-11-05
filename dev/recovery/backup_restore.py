#!/usr/bin/env python3
"""거래 DB를 논리 백업하고 별도 새 DB에 복원하여 거래 재개를 검증합니다."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
IMAGE = "postgres:18.1"


def run(arguments, **kwargs):
    return subprocess.run(arguments, check=True, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, timeout=120, **kwargs).stdout.strip()


def main():
    docker = shutil.which("docker")
    if not docker:
        raise RuntimeError("실행 중인 Docker가 필요합니다.")
    token = uuid.uuid4().hex
    output = ROOT / "dev/runtime/recovery" / ("titan-backup-" + token)
    output.mkdir(parents=True)
    created = []

    def interrupted(*_):
        raise KeyboardInterrupt()

    signal.signal(signal.SIGTERM, interrupted)

    def owned(name):
        actual = run([docker, "inspect", "--format", '{{index .Config.Labels "titan.backup-test"}}', name])
        if actual != token:
            raise RuntimeError("현재 실행이 만든 컨테이너가 아닙니다.")

    def create(role):
        name = "titan-backup-" + role + "-" + token
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        run([docker, "create", "--name", name, "--label", "titan.backup-test=" + token,
             "--memory", "512m", "--cpus", "2", "-p", f"127.0.0.1:{port}:5432",
             "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
             "-e", "POSTGRES_PASSWORD=isolated-test-only", IMAGE])
        created.append(name)
        run([docker, "start", name])
        for _ in range(60):
            try:
                run([docker, "exec", name, "pg_isready", "-h", "127.0.0.1",
                     "-U", "titan", "-d", "titan_test"])
                return name, port
            except subprocess.CalledProcessError:
                time.sleep(1)
        raise TimeoutError("임시 DB 준비 시간 초과")

    def sql(name, statement):
        return run([docker, "exec", "-i", name, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
                    "-U", "titan", "-d", "titan_test"],
                   input="SET timezone='UTC'; SET statement_timeout='60s';\n" + statement)

    def manifest(name):
        # 테이블 목록을 하드코딩하지 않고 업무·마이그레이션 테이블 전체를 비교합니다.
        tables = sql(name, """
            SELECT n.nspname || '.' || c.relname FROM pg_class c
            JOIN pg_namespace n ON n.oid=c.relnamespace
            WHERE n.nspname IN ('exchange','public') AND c.relkind IN ('r','p')
              AND NOT c.relispartition ORDER BY 1;
        """).splitlines()
        if len(tables) < 31 or "exchange.orders" not in tables:
            raise RuntimeError("업무 테이블을 확인하지 못했습니다.")
        result = {"tables": {}, "sequences": {}}
        for table in tables:
            quoted = ".".join('"' + part.replace('"', '""') + '"' for part in table.split("."))
            rows = sql(name, f'SELECT to_jsonb(t)::text FROM {quoted} t ORDER BY to_jsonb(t)::text COLLATE "C";')
            result["tables"][table] = {
                "rows": len(rows.splitlines()) if rows else 0,
                "sha256": hashlib.sha256(rows.encode()).hexdigest(),
            }
        sequences = sql(name, """
            SELECT schemaname || '.' || sequencename FROM pg_sequences
            WHERE schemaname IN ('exchange','public') ORDER BY 1;
        """).splitlines()
        for sequence in sequences:
            quoted = ".".join('"' + part.replace('"', '""') + '"' for part in sequence.split("."))
            result["sequences"][sequence] = sql(name, f"SELECT last_value,is_called FROM {quoted};")
        return result

    def phase(port, phase_name):
        environment = os.environ.copy()
        environment.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                           TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only",
                           TITAN_BACKUP_DIRECTORY=str(output), TITAN_BACKUP_PHASE=phase_name,
                           FINANCIAL_ARCHIVE_DIRECTORY=str(output / ("archives-" + phase_name)))
        with (output / (phase_name + ".log")).open("w") as log:
            process = subprocess.Popen([str(ROOT / "gradlew"), "backupRestoreTest", "--no-daemon"],
                                       cwd=ROOT, env=environment, stdout=log, stderr=subprocess.STDOUT,
                                       start_new_session=True)
            try:
                if process.wait(timeout=240) != 0:
                    raise RuntimeError("거래 검증 실패: " + str(output / (phase_name + ".log")))
            finally:
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGTERM)
                    try:
                        process.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        os.killpg(process.pid, signal.SIGKILL)
                        process.wait(timeout=10)
        report_path = ROOT / "build/test-results/backupRestoreTest/TEST-com.titanexchange.trading.BackupRestoreTest.xml"
        report = ET.parse(report_path).getroot()
        if report.get("tests") != "1" or any(int(report.get(key, "0")) for key in ("failures", "errors", "skipped")):
            raise RuntimeError("거래 검증 테스트의 성공을 확인하지 못했습니다.")
        shutil.copyfile(report_path, output / (phase_name + "-test.xml"))

    try:
        source, source_port = create("source")
        print("원본 임시 DB 거래 준비: " + source, flush=True)
        phase(source_port, "seed")
        original = manifest(source)
        (output / "source-manifest.json").write_text(json.dumps(original, indent=2) + "\n")
        version = sql(source, "SELECT version();")
        backup = output / "database.dump"
        started = time.monotonic()
        with backup.open("wb") as stream:
            subprocess.run([docker, "exec", source, "pg_dump", "-U", "titan", "-d", "titan_test", "-Fc"],
                           stdout=stream, stderr=subprocess.PIPE, check=True, timeout=120)
        backup_seconds = time.monotonic() - started
        owned(source)
        run([docker, "stop", source])
        print("백업 완료·원본 DB 중지. 별도 새 DB에 복원합니다.", flush=True)
        target, target_port = create("target")
        started = time.monotonic()
        with backup.open("rb") as stream:
            subprocess.run([docker, "exec", "-i", target, "pg_restore", "--exit-on-error",
                            "--single-transaction", "--no-owner", "--no-privileges",
                            "-U", "titan", "-d", "titan_test"], stdin=stream,
                           stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=120)
        restore_seconds = time.monotonic() - started
        restored = manifest(target)
        (output / "restored-manifest.json").write_text(json.dumps(restored, indent=2) + "\n")
        if restored != original:
            raise RuntimeError("복원한 테이블 행 수·내용 또는 시퀀스가 원본과 다릅니다.")
        print("전체 테이블·시퀀스 일치 확인. 새 JVM에서 주문장 복구와 거래 재개 검증", flush=True)
        shutil.copytree(output / "archives-seed", output / "archives-verify")
        phase(target_port, "verify")
        result = {"image": IMAGE, "postgres": version, "result": "passed",
                  "method": "pg_dump custom / pg_restore single transaction",
                  "source_stopped_before_restore": True, "tables": len(original["tables"]),
                  "sequences": len(original["sequences"]), "dump_bytes": backup.stat().st_size,
                  "dump_sha256": hashlib.sha256(backup.read_bytes()).hexdigest(),
                  "backup_seconds": backup_seconds, "restore_seconds": restore_seconds,
                  "source_commit": run(["git", "-C", str(ROOT), "rev-parse", "HEAD"]),
                  "working_tree_changes": run(["git", "-C", str(ROOT), "status", "--short"])}
        (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
        print("백업·복원·거래 재개 검증 통과: " + str(output), flush=True)
    finally:
        cleanup_errors = []
        for name in reversed(created):
            try:
                owned(name)
                logs = subprocess.run([docker, "logs", name], text=True, capture_output=True, timeout=20)
                (output / (name + ".log")).write_text(logs.stdout + logs.stderr)
                run([docker, "rm", "-f", "-v", name])
            except Exception as error:
                cleanup_errors.append(f"{name}: {error}")
        if cleanup_errors:
            raise RuntimeError("임시 DB 정리 확인 필요: " + "; ".join(cleanup_errors))


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        details = error.stderr or ""
        print(details.decode() if isinstance(details, bytes) else details, file=sys.stderr)
        sys.exit(error.returncode)
