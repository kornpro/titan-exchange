#!/usr/bin/env python3
"""동일 스키마의 두 실제 Git 버전으로 격리 DB 배포·복귀를 검증합니다."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import subprocess
import tempfile
import time
import uuid
import zipfile

ROOT = Path(__file__).resolve().parents[2]
OLD_REF = "1181d53"  # HTTP 종료 phase 조정 전 버전. 동일 V20 스키마입니다.


def run(args, **kwargs):
    return subprocess.run(args, check=True, text=True, capture_output=True,
                          timeout=120, **kwargs).stdout.strip()


def logged(args, path, **kwargs):
    with path.open("w") as log:
        subprocess.run(args, check=True, stdout=log, stderr=subprocess.STDOUT,
                       timeout=300, **kwargs)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--expand-schema", action="store_true",
                        help="새 임시 빌드에만 테스트 V21 nullable 컬럼을 추가")
    modes.add_argument("--incompatible-schema", action="store_true",
                       help="새 임시 빌드에 이전 주문을 거절하는 테스트 제약 추가")
    args = parser.parse_args(argv)
    docker = shutil.which("docker")
    java_home = os.environ.get("JAVA_HOME")
    if not docker or not java_home:
        raise RuntimeError("Docker와 JAVA_HOME(JDK 25)이 필요합니다.")
    # 보관한 Git 버전과 다른 운영 코드를 실수로 검증하지 않습니다.
    if run(["git", "diff", "HEAD", "--", "src/main", "build.gradle", "settings.gradle", "gradle.lockfile"], cwd=ROOT):
        raise RuntimeError("운영 코드·빌드 설정 변경을 먼저 커밋하세요.")
    if run(["git", "ls-files", "--others", "--exclude-standard", "--", "src/main"], cwd=ROOT):
        raise RuntimeError("추적되지 않은 운영 소스가 있습니다.")
    old = run(["git", "rev-parse", OLD_REF + "^{commit}"], cwd=ROOT)
    new = run(["git", "rev-parse", "HEAD"], cwd=ROOT)
    token = uuid.uuid4().hex
    output = ROOT / "dev/runtime/recovery" / ("titan-release-" + token)
    output.mkdir(parents=True)
    name = "titan-release-" + token
    created = False
    result = {"status": "RUNNING", "old_commit": old, "new_commit": new,
              "scope": "internal engine commands and HTTP readiness",
              "schema_mode": ("test-incompatible-V21" if args.incompatible_schema else
                              "test-expanded-V21" if args.expand_schema else "same-schema-V20")}

    def interrupted(*_):
        raise KeyboardInterrupt()

    signal.signal(signal.SIGTERM, interrupted)

    def sql(text):
        return run([docker, "exec", "-i", name, "psql", "-X", "-v", "ON_ERROR_STOP=1",
                    "-U", "titan", "-d", "titan_test"], input=text)

    try:
        with tempfile.TemporaryDirectory(prefix="titan-release-") as scratch:
            scratch = Path(scratch)
            artifacts = {}
            migrations = {}
            for label, commit in [("old", old), ("new", new)]:
                source = scratch / label
                source.mkdir()
                archive = scratch / (label + ".tar")
                run(["git", "archive", "--format=tar", "-o", str(archive), commit], cwd=ROOT)
                run(["tar", "-xf", str(archive), "-C", str(source)])
                migrations[label] = {p.name: sha(p) for p in (source / "src/main/resources/db/migration").glob("*.sql")}
                if (args.expand_schema or args.incompatible_schema) and label == "new":
                    fixture_name = ("V21__rehearsal_quantity_constraint.sql" if args.incompatible_schema
                                    else "V21__rehearsal_order_note.sql")
                    fixture = ROOT / "dev/recovery/fixtures" / fixture_name
                    target = source / "src/main/resources/db/migration" / fixture.name
                    if any(int(name.split("__")[0][1:]) >= 21 for name in migrations[label]):
                        raise RuntimeError("V21 이상이 이미 있는 버전은 테스트 확장 모드에서 지원하지 않습니다.")
                    shutil.copy2(fixture, target)
                    result["test_migration"] = {"name": fixture.name, "sha256": sha(fixture)}
                logged([str(source / "gradlew"), "bootJar", "--offline", "--no-daemon"], output / (label + "-build.log"), cwd=source)
                jars = [p for p in (source / "build/libs").glob("*.jar") if not p.name.endswith("-plain.jar")]
                if len(jars) != 1:
                    raise RuntimeError("실행 JAR 하나를 확인하지 못했습니다.")
                artifact = output / (label + ".jar")
                shutil.copy2(jars[0], artifact)
                artifacts[label] = {"commit": commit, "sha256": sha(artifact),
                                    "test_migration_added": (args.expand_schema or args.incompatible_schema) and label == "new"}
                unpacked = scratch / (label + "-runtime")
                with zipfile.ZipFile(artifact) as jar:
                    jar.extractall(unpacked)
            if not migrations["old"] or migrations["old"] != migrations["new"]:
                raise RuntimeError("스키마가 다른 버전은 이 리허설에서 지원하지 않습니다.")
            if artifacts["old"]["sha256"] == artifacts["new"]["sha256"]:
                raise RuntimeError("서로 다른 실행 파일이 필요합니다.")
            result["driver_sha256"] = sha(ROOT / "src/test/java/com/titanexchange/trading/DeploymentRehearsalProcess.java")
            result["tool_sha256"] = sha(Path(__file__))
            result["artifacts"] = artifacts
            result["migration_sha256"] = migrations["new"]
            run([docker, "create", "--name", name, "--label", "titan.release-test=" + token,
                 "--memory", "512m", "--cpus", "2", "-p", "127.0.0.1::5432",
                 "-e", "POSTGRES_DB=titan_test", "-e", "POSTGRES_USER=titan",
                 "-e", "POSTGRES_PASSWORD=isolated-test-only", "postgres:18.1"])
            created = True
            run([docker, "start", name])
            for _ in range(60):
                try:
                    run([docker, "exec", name, "pg_isready", "-U", "titan", "-d", "titan_test"])
                    break
                except subprocess.CalledProcessError:
                    time.sleep(1)
            else:
                raise TimeoutError("DB 준비 시간 초과")
            port = run([docker, "inspect", "-f", '{{(index (index .NetworkSettings.Ports "5432/tcp") 0).HostPort}}', name])
            env = os.environ.copy()
            url = "jdbc:postgresql://127.0.0.1:" + port + "/titan_test"
            env.update(TEST_DB_URL=url, TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only",
                       DB_URL=url, DB_USER="titan", DB_PASSWORD="isolated-test-only",
                       TITAN_BACKUP_DIRECTORY=str(output), TITAN_BACKUP_PHASE="seed")
            logged([str(ROOT / "gradlew"), "backupRestoreTest", "--offline", "--no-daemon"], output / "seed.log", cwd=ROOT, env=env)
            driver = scratch / "driver/com/titanexchange/trading"
            driver.mkdir(parents=True)
            shutil.copy2(ROOT / "build/classes/java/test/com/titanexchange/trading/DeploymentRehearsalProcess.class", driver)
            status_sql = (ROOT / "db/operations/deployment_status.sql").read_text()
            (output / "seed-state.txt").write_text(sql(status_sql))
            epochs = []
            stages = [("before", "old"), ("upgrade", "new"), ("rollback", "old")]
            if args.incompatible_schema:
                stages = [("before", "old"), ("prepare-incompatible", "new"), ("reject-incompatible", "old")]
            result["stages"] = [stage for stage, _ in stages]
            for stage, label in stages:
                runtime = scratch / (label + "-runtime/BOOT-INF")
                classpath = os.pathsep.join([str(scratch / "driver"), str(runtime / "classes"), str(runtime / "lib/*")])
                logged([str(Path(java_home) / "bin/java"), "-Xmx256m", "-cp", classpath,
                        "com.titanexchange.trading.DeploymentRehearsalProcess", stage, str(output)],
                       output / (stage + ".log"), env=env, cwd=ROOT)
                if args.expand_schema and stage in ("upgrade", "rollback"):
                    # 새 스키마가 적용·보존되고 기존 컬럼을 쓰는 이전 앱이 동작하는지 확인합니다.
                    sql("""DO $$ BEGIN
                        IF NOT EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version='21' AND success)
                        THEN RAISE EXCEPTION 'test V21 missing'; END IF;
                        IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='exchange'
                          AND table_name='orders' AND column_name='rehearsal_note' AND is_nullable='YES')
                        THEN RAISE EXCEPTION 'test column missing'; END IF;
                    END $$;""")
                    if stage == "upgrade":
                        sql("UPDATE exchange.orders SET rehearsal_note='test-preserved';")
                    else:
                        sql("""DO $$ BEGIN
                            IF (SELECT count(*) FROM exchange.orders WHERE rehearsal_note='test-preserved')<>3
                              OR (SELECT count(*) FROM exchange.orders WHERE rehearsal_note IS NULL)<>1
                            THEN RAISE EXCEPTION 'expanded values not preserved'; END IF;
                        END $$;""")
                    (output / (stage + "-expanded.txt")).write_text(sql(
                        "SELECT rehearsal_note,count(*) FROM exchange.orders GROUP BY rehearsal_note ORDER BY rehearsal_note;"))
                (output / (stage + "-state.txt")).write_text(sql(status_sql))
                owner = sql("SELECT CASE WHEN owner_uuid IS NULL THEN 'RELEASED' ELSE 'OWNED' END FROM exchange.engine_state;")
                if "RELEASED" not in owner or "OWNED" in owner:
                    raise RuntimeError("종료 후 소유권이 남아 있습니다.")
                values = dict(line.split("=", 1) for line in (output / (stage + "-result.txt")).read_text().splitlines() if "=" in line)
                epochs.append(int(values["epoch"]))
            if not epochs[0] < epochs[1] < epochs[2]:
                raise RuntimeError("버전 전환의 소유권 epoch가 증가하지 않았습니다.")
            if args.incompatible_schema:
                sql("""DO $$ BEGIN
                    IF NOT EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version='21' AND success)
                      OR NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname='rehearsal_min_quantity'
                        AND conrelid='exchange.orders'::regclass)
                    THEN RAISE EXCEPTION 'test constraint missing'; END IF;
                END $$;""")
                result.update(status="PASS_EXPECTED_REJECTION", compatibility="INCOMPATIBLE",
                              epochs=epochs, commands=2, trades=1, outbox=2)
            else:
                result.update(status="PASS", epochs=epochs, commands=4, trades=3, outbox=4)
    except BaseException as error:
        result.update(status="FAILED", error_type=type(error).__name__)
        raise
    finally:
        try:
            if created:
                owner = run([docker, "inspect", "-f", '{{index .Config.Labels "titan.release-test"}}', name])
                if owner != token:
                    raise RuntimeError("컨테이너 소유 라벨 불일치: 삭제하지 않습니다.")
                run([docker, "rm", "-fv", name])
        except BaseException as cleanup_error:
            result.update(status="FAILED", cleanup_error_type=type(cleanup_error).__name__)
            raise
        finally:
            record = ["Titan Exchange isolated deployment rehearsal", "status=" + result["status"],
                      "environment=isolated titan_test; no external traffic or wallet",
                      "old_commit=" + old, "new_commit=" + new,
                      "stages=" + ",".join(result.get("stages", [])),
                      "schema=" + result["schema_mode"] + "; no DB downgrade",
                      "checks=HTTP readiness, internal commands, replay, balances, ledger, ownership",
                      "evidence=result.json and stage logs/state/result files",
                      "not_performed=proxy routing, remote auth, HTTP trading, production deployment"]
            for label, artifact in result.get("artifacts", {}).items():
                record.append(label + "_jar_sha256=" + artifact["sha256"])
            (output / "execution-record.txt").write_text("\n".join(record) + "\n")
            (output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
            print("Rehearsal evidence:", output)
    print(result["status"], "commands=", result["commands"], "trades=", result["trades"])
    return output


if __name__ == "__main__":
    main()
