#!/usr/bin/env python3
"""격리 DB에서 소유자 migration과 비소유자 앱의 실제 권한을 확인합니다."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import ssl
import subprocess
import time
import uuid
import zipfile

from connection_rehearsal import ROOT, FEE, free_port, run, stop_app, wait_health, require_tls_rejection
from check_settings import FLAGS, check_settings


def require_permission_denied(result):
    # 실패 문구는 언어에 따라 달라져도 SQLSTATE 42501은 동일합니다.
    if result.returncode == 0 or "42501" not in result.stderr:
        raise RuntimeError("예상한 권한 거절 SQLSTATE 42501이 아닙니다.")


def verify_jwks_logs(path):
    events = []
    for line in path.read_text().splitlines():
        if line.startswith("{"):
            events.append(json.loads(line))
    fetches = [event for event in events if event.get("message", "").startswith("JWKS_FETCH_")]
    for expected in ("JWKS_FETCH_HTTP_SUCCEEDED status=200",
                     "JWKS_FETCH_FAILED reason=HTTP_STATUS status=503",
                     "JWKS_FETCH_FAILED reason=TRANSPORT_ERROR"):
        if not any(event["message"].startswith(expected) for event in fetches):
            raise RuntimeError("공개키 조회 로그 누락: " + expected)
    for event in fetches:
        trace = event.get("uuid")
        if not trace or event.get("root_uuid") != trace:
            raise RuntimeError("공개키 조회 UUID 연결 누락")
        related = [row for row in events if row.get("uuid") == trace]
        starts = [row for row in related if row.get("message", "").startswith("HTTP_STARTED")]
        ends = [row for row in related if row.get("message", "").startswith("HTTP_DISPATCH_FINISHED")]
        if not starts or not ends or not (
                int(starts[0]["sequence"]) < int(event["sequence"]) < int(ends[-1]["sequence"])):
            raise RuntimeError("공개키 조회 로그의 요청 내 순서 불일치")
        if event["message"].startswith("JWKS_FETCH_FAILED"):
            if ends[-1]["message"] != "HTTP_DISPATCH_FINISHED status=401":
                raise RuntimeError("공개키 조회 장애와 인증 거절 연결 실패")
    return {"fetch_logs": len(fetches), "uuid_and_sequence": "PASS", "failure_response": 401}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jwks-cache-expiry", action="store_true", help="실제 5분 캐시 만료도 검증")
    alert_mode = parser.add_mutually_exclusive_group()
    alert_mode.add_argument("--jwks-alert-retry", action="store_true", help="경보 첫 503 응답 후 실제 60초 재전송 검증")
    alert_mode.add_argument("--jwks-alert-response-loss", action="store_true", help="수신 처리 후 응답 유실·멱등 재전송 검증")
    alert_mode.add_argument("--jwks-alert-receiver-restart", action="store_true", help="수신처 처리 기록 저장 후 프로세스 재시작 검증")
    alert_mode.add_argument("--jwks-alert-db-receiver", action="store_true", help="DB 커밋 후 수신처 종료·재시작·멱등 재전송 검증")
    args = parser.parse_args()
    if args.jwks_alert_db_receiver:
        args.jwks_alert_receiver_restart = True
    docker = shutil.which("docker")
    openssl = shutil.which("openssl")
    java_home = os.environ.get("JAVA_HOME")
    if not docker or not java_home or not openssl:
        raise RuntimeError("실행 중인 Docker·OpenSSL과 Java 25 JAVA_HOME이 필요합니다.")
    token = uuid.uuid4().hex
    output = ROOT / "dev/runtime/staging" / ("roles-" + token)
    output.mkdir(parents=True, mode=0o700)
    container = "titan-roles-" + token
    process = None
    log = None
    created = False
    report = {"status": "FAILED", "scope": "ISOLATED_DATABASE_ROLES_TLS",
              "deployment_approval": "NOT_ASSESSED", "checks": [],
              "runner_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest()}

    def owned():
        actual = run([docker, "inspect", "--format", '{{index .Config.Labels "titan.role-test"}}', container])
        if actual != token:
            raise RuntimeError("이번 실행의 컨테이너가 아닙니다.")

    def sql(statement, user="titan", denied=False):
        owned()
        result = subprocess.run([docker, "exec", "-i", container, "psql", "-X", "-qAt",
                                 "-v", "ON_ERROR_STOP=1", "-v", "VERBOSITY=verbose",
                                 "-U", user, "-d", "titan_test"],
                                input="SET statement_timeout='5s';\n" + statement,
                                capture_output=True, text=True, timeout=15)
        if denied:
            require_permission_denied(result)
        elif result.returncode != 0:
            raise RuntimeError("격리 DB SQL 실행 실패: " + result.stderr)
        return result.stdout.strip()

    def record(name, evidence):
        report["checks"].append({"check": name, "evidence": evidence})
        print(name + ": PASS", flush=True)

    def interrupted(*_):
        raise KeyboardInterrupt()

    signal.signal(signal.SIGTERM, interrupted)
    try:
        with (output / "build.log").open("w") as build_log:
            subprocess.run([str(ROOT / "gradlew"), "bootJar", "testClasses", "--offline", "--no-daemon"],
                           cwd=ROOT, check=True, stdout=build_log, stderr=subprocess.STDOUT, timeout=180)
        artifact = output / "app.jar"
        shutil.copy2(ROOT / "build/libs/titan-exchange-0.1.0-SNAPSHOT.jar", artifact)
        report["jar_sha256"] = hashlib.sha256(artifact.read_bytes()).hexdigest()
        report["source_commit"] = run(["git", "rev-parse", "HEAD"], cwd=ROOT)
        report["working_tree_dirty"] = bool(run(["git", "status", "--porcelain"], cwd=ROOT))
        run([openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
             "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
             "-keyout", str(output / "server.key"), "-out", str(output / "server.crt")])
        (output / "server.key").chmod(0o600)
        run([openssl, "pkcs12", "-export", "-inkey", str(output / "server.key"),
             "-in", str(output / "server.crt"), "-out", str(output / "server.p12"),
             "-passout", "pass:isolated-test-only"])
        (output / "server.p12").chmod(0o600)
        context = ssl.create_default_context(cafile=str(output / "server.crt"))
        tls_options = ["-Dserver.ssl.enabled=true", "-Dserver.ssl.key-store=" + str(output / "server.p12"),
                       "-Dserver.ssl.key-store-type=PKCS12", "-Dserver.ssl.key-store-password=isolated-test-only"]
        db_port, app_port = free_port(), free_port()
        run([docker, "create", "--name", container, "--label", "titan.role-test=" + token,
             "--memory", "512m", "--cpus", "2", "-p", f"127.0.0.1:{db_port}:5432",
             "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
             "-e", "POSTGRES_PASSWORD=isolated-test-only", "--entrypoint", "/bin/sh", "postgres:18.1",
             "-c", "chown postgres:postgres /tmp/server.key && exec docker-entrypoint.sh postgres "
             "-c ssl=on -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key"])
        created = True
        for name in ("server.crt", "server.key"):
            run([docker, "cp", str(output / name), container + ":/tmp/" + name])
        run([docker, "start", container])
        for _ in range(60):
            ready = subprocess.run([docker, "exec", container, "pg_isready", "-U", "titan"],
                                   capture_output=True, timeout=10)
            if ready.returncode == 0:
                break
            time.sleep(1)
        else:
            raise RuntimeError("DB 시작 제한 시간 초과")
        role_sql = ROOT / "db/operations/create_database_roles.sql"
        grant_sql = ROOT / "db/operations/grant_application_access.sql"
        report["sql_sha256"] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                                for p in (role_sql, grant_sql)}
        sql(role_sql.read_text())
        sql("ALTER ROLE titan_app PASSWORD 'isolated-app-only'; "
            "ALTER ROLE titan_migrator PASSWORD 'isolated-migration-only';")
        env = {name: os.environ[name] for name in ("PATH", "HOME", "LANG") if name in os.environ}
        env.update({name: "false" for name in FLAGS})
        env.update(DB_URL=f"jdbc:postgresql://localhost:{db_port}/titan_test?sslmode=verify-full&sslrootcert={output / 'server.crt'}",
                   DB_USER="titan_app", DB_PASSWORD="isolated-app-only",
                   SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(app_port),
                   TITAN_TRADING_FEE_ACCOUNT_ID=FEE)
        base = f"https://localhost:{app_port}/actuator/health/"

        def start(migrate):
            nonlocal process, log
            app_env = env.copy()
            app_env["TRADING_ENGINE_ENABLED"] = "false" if migrate else "true"
            settings = check_settings(app_env)
            if settings["settings_status"] != "PASS":
                raise RuntimeError("생성한 역할·TLS 설정이 검사 계약을 만족하지 않습니다.")
            record("settings-migration" if migrate else "settings-runtime", settings)
            options = ["-Dspring.flyway.enabled=" + str(migrate).lower()]
            if migrate:
                options += ["-Dspring.flyway.user=titan_migrator",
                            "-Dspring.flyway.password=isolated-migration-only"]
            log = (output / ("migration.log" if migrate else "runtime.log")).open("w")
            process = subprocess.Popen([str(Path(java_home) / "bin/java"), "-Xmx256m",
                                        "-Dspring.config.location=classpath:/application.yml",
                                        *tls_options, *options, "-jar", str(artifact)],
                                       cwd=output, env=app_env, stdout=log, stderr=subprocess.STDOUT)
            wait_health(process, base + "liveness", context, (200, {"status": "UP"}))

        start(True)
        stop_app(process)
        log.close()
        owners = sql("SELECT bool_and(tableowner='titan_migrator') FROM pg_tables "
                     "WHERE schemaname IN ('exchange','simulated_wallet') "
                     "OR (schemaname='public' AND tablename='flyway_schema_history');")
        if owners != "t":
            raise RuntimeError("migration 소유자가 올바르지 않습니다.")
        record("migration-owner", "titan_migrator")
        sql(grant_sql.read_text().replace("\\ir restrict_reference_writes.sql", (ROOT / "db/operations/restrict_reference_writes.sql").read_text()), "titan_migrator")
        # 참조 대상의 삭제와 식별자 변경은 막고, 정상 상태 변경은 허용합니다.
        for statement in (
                "DELETE FROM exchange.accounts WHERE false;",
                "UPDATE exchange.orders SET id=id WHERE false;",
                "UPDATE exchange.reference_rules SET name=name WHERE false;"):
            sql(statement, "titan_app", denied=True)
        sql("UPDATE exchange.orders SET status=status WHERE false;", "titan_app")
        record("reference-delete-and-identity-update-denied", "42501; ordinary status update allowed")
        sql(f"INSERT INTO exchange.accounts(id,kind,status) VALUES ('{FEE}','FEE','ACTIVE');",
            "titan_migrator")
        # 새 테이블은 기본 읽기만 허용합니다. 명시적으로 쓰기를 부여한 뒤 DML을 확인합니다.
        sql("CREATE TABLE exchange.role_probe(id integer PRIMARY KEY, value text);", "titan_migrator")
        sql("INSERT INTO exchange.role_probe VALUES (1,'denied');", "titan_app", denied=True)
        record("new-table-default-read-only", "42501")
        sql("GRANT INSERT,UPDATE,DELETE ON exchange.role_probe TO titan_app;", "titan_migrator")
        result = sql("INSERT INTO exchange.role_probe VALUES (1,'before'); "
                     "UPDATE exchange.role_probe SET value='after' WHERE id=1; "
                     "SELECT value FROM exchange.role_probe WHERE id=1; "
                     "DELETE FROM exchange.role_probe WHERE id=1;", "titan_app")
        if result != "after":
            raise RuntimeError("앱 DML 결과가 올바르지 않습니다.")
        record("app-dml-new-table", "SELECT INSERT UPDATE DELETE")
        blocked = {
            "create-table": "CREATE TABLE exchange.forbidden(id integer);",
            "public-create-table": "CREATE TABLE public.forbidden(id integer);",
            "temporary-table": "CREATE TEMP TABLE forbidden(id integer);",
            "create-schema": "CREATE SCHEMA forbidden;",
            "alter-table": "ALTER TABLE exchange.role_probe ADD COLUMN forbidden int;",
            "drop-table": "DROP TABLE exchange.role_probe;",
            "truncate": "TRUNCATE exchange.role_probe;",
            "migration-history": "SELECT * FROM public.flyway_schema_history;",
            "simulated-wallet": "SELECT * FROM simulated_wallet.transfers;",
            "assume-migrator": "SET ROLE titan_migrator;",
            "create-role": "CREATE ROLE forbidden;",
        }
        for name, statement in blocked.items():
            sql(statement, "titan_app", denied=True)
            record("denied-" + name, "42501")
        sql("DROP TABLE exchange.role_probe;", "titan_migrator")
        start(False)
        record("runtime-ready-without-migration-credentials",
               wait_health(process, base + "readiness", context, (200, {"status": "UP"})))
        require_tls_rejection(base + "liveness", ssl.create_default_context())
        record("https-untrusted-certificate", "CERTIFICATE_VERIFY_FAILED")
        require_tls_rejection(base.replace("localhost", "127.0.0.1") + "liveness", context)
        record("https-wrong-hostname", "CERTIFICATE_VERIFY_FAILED")
        identity = sql("SELECT count(*) > 0 AND bool_and(a.usename='titan_app' AND NOT r.rolsuper AND s.ssl) "
                       "FROM pg_stat_activity a JOIN pg_roles r ON r.rolname=a.usename JOIN pg_stat_ssl s ON s.pid=a.pid "
                       "WHERE a.datname='titan_test' AND a.client_addr IS NOT NULL;")
        if identity != "t":
            raise RuntimeError("실제 앱 DB 세션 역할이 올바르지 않습니다.")
        record("runtime-session-role", "titan_app / non-superuser / TLS")
        stop_app(process)
        log.close()
        partition_file = ROOT / "db/operations/create_partitions.sql"
        seed_file = ROOT / "dev/staging/fixtures/role_trading_seed.sql"
        opening_file = ROOT / "dev/opening-ledger.sql"
        for path in (partition_file, seed_file, opening_file):
            report["sql_sha256"][str(path.relative_to(ROOT))] = hashlib.sha256(path.read_bytes()).hexdigest()
        # UTC 현재 월과 다음 월을 실제 운영 SQL로 준비합니다. DEFAULT 파티션은 쓰지 않습니다.
        partition_sql = ("SELECT to_char(date_trunc('month',now() AT TIME ZONE 'UTC'),'YYYY-MM-DD') "
                         "AS start_month \\gset\n\\set month_count 2\n" + partition_file.read_text())
        sql(partition_sql, "titan_app", denied=True)
        record("denied-create-monthly-partitions", "42501")
        sql(partition_sql, "titan_migrator")
        # 이미 파티션과 그 인덱스가 있는 DB에서도 권한 재적용이 성공해야 합니다.
        restrictions = (ROOT / "db/operations/restrict_reference_writes.sql").read_text()
        sql(grant_sql.read_text().replace("\\ir restrict_reference_writes.sql", restrictions),
            "titan_migrator")
        record("reference-permissions-reapplied-with-partitions", "PASS")
        partition_count = sql("SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                              "WHERE n.nspname='exchange' AND c.relispartition AND c.relkind='r' "
                              "AND pg_get_userbyid(c.relowner)='titan_migrator' "
                              "AND has_table_privilege('titan_app',c.oid,'SELECT') "
                              "AND NOT has_table_privilege('titan_app',c.oid,'INSERT');")
        if partition_count != "12":
            raise RuntimeError("6개 테이블의 두 달 파티션 소유자·앱 권한이 올바르지 않습니다.")
        record("monthly-partitions-owner-and-app-access", 12)
        sql(seed_file.read_text(), "titan_migrator")
        sql(opening_file.read_text(), "titan_migrator")
        runtime = output / "runtime"
        with zipfile.ZipFile(artifact) as jar:
            jar.extractall(runtime)
        driver_source = ROOT / "src/test/java/com/titanexchange/trading/DatabaseRoleTradingProcess.java"
        report["trading_driver_sha256"] = hashlib.sha256(driver_source.read_bytes()).hexdigest()
        driver = output / "driver/com/titanexchange/trading"
        driver.mkdir(parents=True)
        shutil.copy2(ROOT / "build/classes/java/test/com/titanexchange/trading/DatabaseRoleTradingProcess.class", driver)
        client_source = ROOT / "src/test/java/com/titanexchange/trading/RoleHttpsClient.java"
        report["https_client_sha256"] = hashlib.sha256(client_source.read_bytes()).hexdigest()
        shutil.copy2(ROOT / "build/classes/java/test/com/titanexchange/trading/RoleHttpsClient.class", driver)
        receiver_source = ROOT / "src/test/java/com/titanexchange/trading/PersistentAlertReceiver.java"
        report["persistent_receiver_sha256"] = hashlib.sha256(receiver_source.read_bytes()).hexdigest()
        shutil.copy2(ROOT / "build/classes/java/test/com/titanexchange/trading/PersistentAlertReceiver.class", driver)
        inbox_source = ROOT / "src/test/java/com/titanexchange/trading/DatabaseAlertInbox.java"
        report["database_inbox_sha256"] = hashlib.sha256(inbox_source.read_bytes()).hexdigest()
        for name in ("DatabaseAlertInbox.class", "DatabaseAlertInbox$Result.class"):
            shutil.copy2(ROOT / "build/classes/java/test/com/titanexchange/trading" / name, driver)
        if args.jwks_alert_db_receiver:
            sql("CREATE ROLE titan_receiver LOGIN PASSWORD 'isolated-receiver-only'; "
                "GRANT CONNECT ON DATABASE titan_test TO titan_receiver;")
            env.update(RECEIVER_DB_USER="titan_receiver", RECEIVER_DB_PASSWORD="isolated-receiver-only")
        # 서버 개인키 저장소와 별개로, 공개 인증서만 가진 명시적 신뢰 저장소를 만듭니다.
        run([str(Path(java_home) / "bin/keytool"), "-importcert", "-noprompt", "-alias", "local-test",
             "-file", str(output / "server.crt"), "-keystore", str(output / "trust.p12"),
             "-storetype", "PKCS12", "-storepass", "isolated-test-only"])
        (output / "trust.p12").chmod(0o600)
        trust_options = ["-Djavax.net.ssl.trustStore=" + str(output / "trust.p12"),
                         "-Djavax.net.ssl.trustStoreType=PKCS12", "-Djavax.net.ssl.trustStorePassword=isolated-test-only"]
        classpath = os.pathsep.join([str(output / "driver"), str(runtime / "BOOT-INF/classes"),
                                    str(runtime / "BOOT-INF/lib/*")])
        previous = None
        for stage in ("trade", "restart-replay"):
            if args.jwks_alert_db_receiver:
                schema = "receiver_test_" + uuid.uuid4().hex
                sql(f"CREATE SCHEMA {schema}; "
                    f"CREATE TABLE {schema}.inbox(request_id uuid PRIMARY KEY, body text NOT NULL); "
                    f"CREATE TABLE {schema}.effects(id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, "
                    f"request_id uuid NOT NULL REFERENCES {schema}.inbox(request_id), body text NOT NULL); "
                    f"GRANT USAGE ON SCHEMA {schema} TO titan_receiver; "
                    f"GRANT SELECT, INSERT ON ALL TABLES IN SCHEMA {schema} TO titan_receiver; "
                    f"GRANT USAGE ON ALL SEQUENCES IN SCHEMA {schema} TO titan_receiver;")
                env["RECEIVER_DB_SCHEMA"] = schema
            result_file = output / (stage + ".properties")
            log = (output / (stage + ".log")).open("w")
            expiry_file = output / "jwks-cache-expiry.properties"
            expiry_args = [str(expiry_file)] if args.jwks_cache_expiry and stage == "trade" else []
            process = subprocess.Popen([str(Path(java_home) / "bin/java"), "-Xmx256m",
                                        "-Dspring.config.location=classpath:/application.yml",
                                        "-Dtitan.test.jwks-alert-retry=" + str(args.jwks_alert_retry).lower(),
                                        "-Dtitan.test.jwks-alert-response-loss=" + str(args.jwks_alert_response_loss).lower(),
                                        "-Dtitan.test.jwks-alert-receiver-restart=" + str(args.jwks_alert_receiver_restart).lower(),
                                        *tls_options, *trust_options, "-cp", classpath,
                                        "com.titanexchange.trading.DatabaseRoleTradingProcess", str(result_file), *expiry_args],
                                       cwd=output, env=env, stdout=log, stderr=subprocess.STDOUT)
            if process.wait(timeout=600 if expiry_args else (200 if (args.jwks_alert_retry or args.jwks_alert_response_loss or args.jwks_alert_receiver_restart) else 90)) != 0:
                raise RuntimeError("분리 계정 거래 검증 실패: " + stage)
            log.close()
            record("jwks-logs-" + stage, verify_jwks_logs(output / (stage + ".log")))
            if expiry_args:
                expiry = dict(line.split("=", 1) for line in expiry_file.read_text().splitlines())
                record("jwks-cache-expiry", expiry)
            values = dict(line.split("=", 1) for line in result_file.read_text().splitlines())
            if previous:
                if int(values["epoch"]) <= int(previous["epoch"]):
                    raise RuntimeError("재시작 소유권 epoch가 증가하지 않았습니다.")
                if {k: v for k, v in values.items() if k not in ("epoch", "coldDelayMillis")} != {
                        k: v for k, v in previous.items() if k not in ("epoch", "coldDelayMillis")}:
                    raise RuntimeError("재시작 재요청의 결과가 달라졌습니다.")
            previous = values
            record("app-role-" + stage, values)
            if args.jwks_alert_db_receiver:
                evidence = sql(f"SELECT json_build_object('inbox', (SELECT count(*) FROM {schema}.inbox), "
                               f"'effects', (SELECT count(*) FROM {schema}.effects), "
                               f"'distinct_keys', (SELECT count(DISTINCT request_id) FROM {schema}.effects), "
                               f"'matching', (SELECT count(*) FROM {schema}.effects e JOIN {schema}.inbox i "
                               f"ON i.request_id=e.request_id AND i.body=e.body));")
                counts = json.loads(evidence)
                if counts != {"inbox": 3, "effects": 3, "distinct_keys": 3, "matching": 3}:
                    raise RuntimeError("DB 수신처 처리 결과 불일치")
                record("database-receiver-" + stage, counts)

        report["status"] = "PASS"
    except BaseException as error:
        report["failure_type"] = type(error).__name__
        raise
    finally:
        try:
            stop_app(process)
        except Exception:
            report["status"] = "FAILED"
            report["app_cleanup"] = "FAILED"
        if log:
            log.close()
        if created:
            try:
                owned()
                run([docker, "rm", "-f", container])
                report["container_cleanup"] = "REMOVED"
            except Exception:
                report["status"] = "FAILED"
                report["container_cleanup"] = "FAILED"
        (output / "result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        print("검증 기록: " + str(output), flush=True)
    if report["status"] != "PASS":
        raise RuntimeError("역할 검증 또는 정리에 실패했습니다.")


if __name__ == "__main__":
    main()
