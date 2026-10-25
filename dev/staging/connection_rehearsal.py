#!/usr/bin/env python3
"""새 PostgreSQL과 실제 JAR로 TLS·상태 점검을 검증합니다. 기존 서버는 건드리지 않습니다."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import socket
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

from check_settings import FLAGS, check_settings

ROOT = Path(__file__).resolve().parents[2]
FEE = "10000000-0000-0000-0000-000000000001"


def run(args, **kwargs):
    return subprocess.run(args, check=True, capture_output=True, text=True,
                          timeout=120, **kwargs).stdout.strip()


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def health(url, context):
    # 프록시 환경 변수와 리다이렉트에 의해 다른 대상으로 이동하지 않습니다.
    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            return None
    client = urllib.request.build_opener(
        urllib.request.ProxyHandler({}), urllib.request.HTTPSHandler(context=context), NoRedirect())
    try:
        response = client.open(url, timeout=4)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.code, json.loads(response.read(4096))


def wait_health(process, url, context, expected, seconds=90):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError("앱이 상태 확인 전에 종료됐습니다.")
        try:
            actual = health(url, context)
            if actual == expected:
                return actual
        except (OSError, ValueError, urllib.error.URLError):
            pass
        time.sleep(1)
    raise RuntimeError("예상 상태 응답을 제한 시간 안에 확인하지 못했습니다.")


def require_tls_rejection(url, context):
    try:
        health(url, context)
    except urllib.error.URLError as error:
        if isinstance(error.reason, ssl.SSLCertVerificationError):
            return
        raise RuntimeError("인증서 오류가 아닌 이유로 연결이 실패했습니다.") from None
    raise RuntimeError("거절해야 할 TLS 연결이 성공했습니다.")


def verify_jdbc_rejection(exit_code, log_text, reason):
    """시작 실패만 보지 않고 PostgreSQL 드라이버의 정확한 TLS 원인을 확인합니다."""
    markers = {
        "untrusted-ca": "sun.security.provider.certpath.SunCertPathBuilderException",
        "wrong-hostname": "org.postgresql.ssl.MakeSSL.verifyPeerName",
    }
    marker = markers[reason]
    if (exit_code <= 0 or "org.postgresql.util.PSQLException" not in log_text
            or marker.lower() not in log_text.lower()):
        raise RuntimeError("예상한 JDBC TLS 거절 원인을 확인하지 못했습니다.")
    return {"exit_code": exit_code, "reason": reason, "jdbc_tls_cause_verified": True}


def stop_app(process):
    if process is None or process.poll() is not None:
        return
    process.terminate()
    try:
        process.wait(timeout=45)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=10)
        raise RuntimeError("앱 정상 종료 제한을 초과했습니다.")


def main():
    docker = shutil.which("docker")
    openssl = shutil.which("openssl")
    java_home = os.environ.get("JAVA_HOME")
    if not docker or not openssl or not java_home:
        raise RuntimeError("Docker·OpenSSL·Java 25 JAVA_HOME이 필요합니다.")
    java = str(Path(java_home) / "bin/java")
    token = uuid.uuid4().hex
    output = ROOT / "dev/runtime/staging" / token
    output.mkdir(parents=True, mode=0o700)
    container = "titan-staging-" + token
    created = False
    process = None
    log = None
    starts = 0
    report = {"runner_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
              "status": "FAILED", "scope": "ISOLATED_LOCAL_CONNECTIONS",
              "deployment_approval": "NOT_ASSESSED", "checks": []}

    def record(name, evidence):
        report["checks"].append({"check": name, "evidence": evidence})
        print(name + ": PASS", flush=True)

    def owned():
        owner = run([docker, "inspect", "--format",
                     '{{index .Config.Labels "titan.staging-test"}}', container])
        if owner != token:
            raise RuntimeError("현재 실행 소유 컨테이너가 아닙니다.")

    def sql(statement):
        owned()
        return run([docker, "exec", "-i", container, "psql", "-X", "-qAt",
                    "-v", "ON_ERROR_STOP=1", "-U", "titan", "-d", "titan_test"],
                   input="SET statement_timeout='5s';\n" + statement)

    def wait_db():
        for _ in range(60):
            result = subprocess.run([docker, "exec", container, "pg_isready",
                                     "-U", "titan", "-d", "titan_test"], capture_output=True, timeout=10)
            if result.returncode == 0:
                return
            time.sleep(1)
        raise RuntimeError("격리 DB 시작 제한 시간 초과")

    def interrupted(*_):
        raise KeyboardInterrupt()

    signal.signal(signal.SIGTERM, interrupted)
    try:
        with (output / "build.log").open("w") as build_log:
            subprocess.run([str(ROOT / "gradlew"), "bootJar", "--offline", "--no-daemon"],
                           cwd=ROOT, check=True, stdout=build_log, stderr=subprocess.STDOUT,
                           timeout=180)
        artifact = output / "app.jar"
        shutil.copy2(ROOT / "build/libs/titan-exchange-0.1.0-SNAPSHOT.jar", artifact)
        report["jar_sha256"] = hashlib.sha256(artifact.read_bytes()).hexdigest()
        report["source_commit"] = run(["git", "rev-parse", "HEAD"], cwd=ROOT)
        report["working_tree_dirty"] = bool(run(["git", "status", "--porcelain"], cwd=ROOT))
        run([openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
             "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost",
             "-keyout", str(output / "server.key"), "-out", str(output / "server.crt")])
        (output / "server.key").chmod(0o600)
        # 서버 인증서와 관계없는 유효한 인증서입니다. 파일 누락 오류와 구분합니다.
        run([openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
             "-subj", "/CN=unrelated-test-ca", "-keyout", str(output / "unrelated.key"),
             "-out", str(output / "unrelated.crt")])
        (output / "unrelated.key").chmod(0o600)
        run([openssl, "pkcs12", "-export", "-inkey", str(output / "server.key"),
             "-in", str(output / "server.crt"), "-out", str(output / "server.p12"),
             "-passout", "pass:isolated-test-only"])
        (output / "server.p12").chmod(0o600)
        db_port, app_port = free_port(), free_port()
        run([docker, "create", "--name", container, "--label", "titan.staging-test=" + token,
             "--memory", "512m", "--cpus", "2", "-p", f"127.0.0.1:{db_port}:5432",
             "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
             "-e", "POSTGRES_PASSWORD=isolated-test-only", "--entrypoint", "/bin/sh", "postgres:18.1",
             "-c", "chown postgres:postgres /tmp/server.key && exec docker-entrypoint.sh postgres "
             "-c ssl=on -c ssl_cert_file=/tmp/server.crt -c ssl_key_file=/tmp/server.key"])
        created = True
        for name in ("server.crt", "server.key"):
            run([docker, "cp", str(output / name), container + ":/tmp/" + name])
        run([docker, "start", container])
        wait_db()
        env = {name: os.environ[name] for name in ("PATH", "HOME", "LANG") if name in os.environ}
        env.update({name: "false" for name in FLAGS})
        env.update(DB_URL=f"jdbc:postgresql://localhost:{db_port}/titan_test?sslmode=verify-full&sslrootcert={output / 'server.crt'}",
                   DB_USER="titan", DB_PASSWORD="isolated-test-only",
                   SERVER_ADDRESS="127.0.0.1", SERVER_PORT=str(app_port),
                   TITAN_TRADING_FEE_ACCOUNT_ID=FEE)
        context = ssl.create_default_context(cafile=str(output / "server.crt"))
        base = f"https://localhost:{app_port}/actuator/health/"

        def start(engine, jdbc_url=None, expected_failure=None):
            nonlocal process, log, starts
            starts += 1
            env["TRADING_ENGINE_ENABLED"] = "true" if engine else "false"
            app_env = env.copy()
            if jdbc_url is not None:
                app_env["DB_URL"] = jdbc_url
            settings = check_settings(app_env)
            if settings["settings_status"] != "PASS":
                raise RuntimeError("생성한 격리 설정이 검사 계약을 만족하지 않습니다.")
            record("settings-engine-" + str(engine).lower(), settings)
            log = (output / f"app-{starts}.log").open("w")
            process = subprocess.Popen([
                java, "-Xmx256m", "-Dspring.config.location=classpath:/application.yml",
                "-Dserver.ssl.enabled=true", "-Dserver.ssl.key-store=" + str(output / "server.p12"),
                "-Dserver.ssl.key-store-type=PKCS12", "-Dserver.ssl.key-store-password=isolated-test-only",
                "-jar", str(artifact)], cwd=output, env=app_env, stdout=log, stderr=subprocess.STDOUT)
            if expected_failure:
                try:
                    exit_code = process.wait(timeout=45)
                except subprocess.TimeoutExpired:
                    raise RuntimeError("잘못된 DB TLS 설정으로 앱이 종료되지 않았습니다.") from None
                log.close()
                evidence = verify_jdbc_rejection(
                    exit_code, (output / f"app-{starts}.log").read_text(), expected_failure)
                evidence["log_file"] = f"app-{starts}.log"
                return evidence
            wait_health(process, base + "liveness", context, (200, {"status": "UP"}))

        start(False)
        record("engine-disabled", wait_health(process, base + "readiness", context,
                                              (503, {"status": "OUT_OF_SERVICE"})))
        # 이 시점에서 TCP 세션은 JDBC 앱 연결뿐입니다. 관리 SQL은 Unix socket을 씁니다.
        tls = sql("SELECT count(*) > 0 AND bool_and(s.ssl) FROM pg_stat_activity a "
                  "JOIN pg_stat_ssl s ON s.pid=a.pid WHERE a.datname='titan_test' "
                  "AND a.usename='titan' AND a.client_addr IS NOT NULL;")
        if tls != "t":
            raise RuntimeError("JDBC 세션의 TLS 사용을 확인하지 못했습니다.")
        record("jdbc-tls", {"all_app_tcp_sessions_encrypted": True})
        stop_app(process)
        log.close()
        sql(f"INSERT INTO exchange.accounts(id,kind,status) VALUES ('{FEE}','FEE','ACTIVE');")
        # 같은 JAR·DB·자격 정보에서 URL의 신뢰 인증서 또는 호스트만 바꿉니다.
        state_sql = ("SELECT json_build_object('engine', (SELECT row_to_json(e) FROM exchange.engine_state e), "
                     "'migrations', (SELECT count(*) FROM public.flyway_schema_history), "
                     "'accounts', (SELECT count(*) FROM exchange.accounts))::text;")
        before = sql(state_sql)
        bad_urls = {
            "untrusted-ca": env["DB_URL"].replace("server.crt", "unrelated.crt"),
            "wrong-hostname": env["DB_URL"].replace("//localhost:", "//127.0.0.1:"),
        }
        for reason, jdbc_url in bad_urls.items():
            evidence = start(True, jdbc_url=jdbc_url, expected_failure=reason)
            if sql(state_sql) != before:
                raise RuntimeError("JDBC 거절 뒤 엔진·마이그레이션·계정 상태가 변경됐습니다.")
            evidence["bootstrap_state_unchanged"] = True
            record("jdbc-" + reason, evidence)
        start(True)
        record("engine-ready", wait_health(process, base + "readiness", context, (200, {"status": "UP"})))
        require_tls_rejection(base + "liveness", ssl.create_default_context())
        record("https-untrusted-certificate", "CERTIFICATE_VERIFY_FAILED")
        require_tls_rejection(base.replace("localhost", "127.0.0.1") + "liveness", context)
        record("https-wrong-hostname", "CERTIFICATE_VERIFY_FAILED")
        owned()
        run([docker, "stop", "--time", "10", container])
        record("database-down-readiness", wait_health(process, base + "readiness", context,
                                                       (503, {"status": "DOWN"}), seconds=60))
        alive = health(base + "liveness", context)
        if alive != (200, {"status": "UP"}):
            raise RuntimeError("DB 중단 중 liveness가 정상이지 않습니다.")
        record("database-down-liveness", alive)
        # DB 세션 소유권 유실 후 엔진의 복구를 추정하지 않고 앱을 다시 시작합니다.
        stop_app(process)
        log.close()
        owned()
        run([docker, "start", container])
        wait_db()
        start(True)
        record("restart-ready", wait_health(process, base + "readiness", context, (200, {"status": "UP"})))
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
        raise RuntimeError("격리 검증 또는 정리에 실패했습니다.")


if __name__ == "__main__":
    if len(sys.argv) != 1:
        raise SystemExit("명령 인수는 지원하지 않습니다. 격리 로컬 환경만 생성합니다.")
    main()
