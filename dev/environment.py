"""로컬 개발 환경의 단일 진입점. 비밀과 Docker 데이터는 삭제하지 않습니다."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parent.parent
RUNTIME = ROOT / "dev/runtime"
FEATURES = {"redis", "kafka", "logs", "analytics", "data"}


def selected_features(profile, extra):
    features = set(FEATURES) if profile == "full" else set()
    if extra:
        features.update(extra.split(","))
    unknown = features - FEATURES
    if unknown:
        raise ValueError("알 수 없는 기능: " + ", ".join(sorted(unknown)))
    if "analytics" in features:
        features.add("kafka")
    return features


def java_environment():
    env = os.environ.copy()
    candidates = []
    if env.get("JAVA_HOME"):
        candidates.append(Path(env["JAVA_HOME"]))
    executable = shutil.which("java")
    if executable:
        candidates.append(Path(executable).resolve().parent.parent)
    if sys.platform == "darwin":
        result = subprocess.run(["/usr/libexec/java_home", "-v", "25"],
                                capture_output=True, text=True)
        if result.returncode == 0:
            candidates.append(Path(result.stdout.strip()))
    # IntelliJ/Gradle이 이미 설치한 도구를 재사용합니다. 전역 Java 설정은 바꾸지 않습니다.
    jdks = Path.home() / ".gradle/jdks"
    candidates.extend(sorted(jdks.glob("*/Contents/Home")))
    candidates.extend(sorted(jdks.glob("*/*/Contents/Home")))
    candidates.extend(sorted(jdks.glob("*")))
    for home in candidates:
        release = home / "release"
        if release.is_file() and (home / "bin/java").is_file():
            version = next((line for line in release.read_text().splitlines()
                            if line.startswith("JAVA_VERSION=")), "")
            if version.startswith('JAVA_VERSION="25.') or version == 'JAVA_VERSION="25"':
                env["JAVA_HOME"] = str(home)
                env["PATH"] = str(home / "bin") + ":" + env.get("PATH", "")
                break
    return env


class Environment:
    def __init__(self, args):
        self.args = args
        self.features = selected_features(args.profile, args.with_features)
        self.env = java_environment()

    def run(self, *command, **kwargs):
        print("→ " + " ".join(command), flush=True)
        if not self.args.dry_run:
            kwargs.setdefault("timeout", 900)
            subprocess.run(command, cwd=ROOT, env=self.env, check=True, **kwargs)

    def doctor(self):
        missing = [name for name in ("docker", "openssl", "curl") if not shutil.which(name)]
        java = Path(self.env.get("JAVA_HOME", "/missing")) / "bin/java"
        if not java.is_file():
            missing.append("JDK 25 (JAVA_HOME)")
        if missing:
            raise ValueError("필수 도구 없음: " + ", ".join(missing)
                             + ". 설치 안내: titan-exchange-docs/development/environment/01-install.md")
        result = subprocess.run([str(java), "-version"], capture_output=True, text=True)
        if result.returncode or 'version "25' not in result.stderr:
            raise ValueError("JAVA_HOME은 JDK 25를 가리켜야 합니다.")
        self.run("docker", "compose", "version", timeout=30)
        self.run("docker", "info", "--format", "Docker: {{.ServerVersion}} / memory: {{.MemTotal}} bytes", timeout=30)
        if {"logs", "analytics"} <= self.features and not self.args.dry_run:
            memory = subprocess.check_output(["docker", "info", "--format", "{{.MemTotal}}"],
                                             env=self.env, text=True, timeout=30)
            if int(memory.strip()) < (14 if "data" in self.features else 12) * 1024 ** 3:
                raise ValueError("선택 구성에 필요한 Docker 메모리가 부족합니다. full은 14GiB 이상 필요합니다. Resources > Memory에서 늘리거나 base를 사용하세요.")
        print("사용할 JDK: " + self.env["JAVA_HOME"])
        print("필수 도구 확인 완료. full 구성은 Docker 메모리 14GiB 이상을 요구하며 16GB 이상 설정을 권장합니다.")

    def configure(self):
        if self.args.dry_run:
            return
        RUNTIME.mkdir(parents=True, exist_ok=True)
        if "analytics" in self.features:
            path = RUNTIME / "environment-secrets.json"
            if self.args.command in ("status", "logs", "stop", "verify"):
                if path.exists():
                    self.env.update(json.loads(path.read_text()))
                self.env.setdefault("ANALYTICS_PASSWORD", "not-configured")
            elif not path.exists():
                # 새 파일만 생성합니다. 이미 있는 암호/고객 가명 키는 교체하지 않습니다.
                with path.open("x") as stream:
                    os.chmod(path, 0o600)
                    json.dump({key: self.env.get(key) or secrets.token_hex(32)
                               for key in ("ANALYTICS_PASSWORD", "ANALYTICS_SUBJECT_KEY")}, stream)
            if path.exists():
                self.env.update(json.loads(path.read_text()))
        self.env.update({
            "KAFKA_ENABLED": str("kafka" in self.features).lower(),
            "MARKET_REDIS_ENABLED": str("redis" in self.features).lower(),
            "ANALYTICS_ENABLED": str("analytics" in self.features).lower(),
            "TITAN_CAPTURE_ANALYTICS": str("analytics" in self.features).lower(),
            "TITAN_LARGE_DATA_ENABLED": str("data" in self.features).lower(),
            "HISTORY_REPLICA_URL": "",
            "HISTORY_SHARD_URLS": "",
            "HISTORY_DB_USER": "",
            "HISTORY_DB_PASSWORD": "",
            "ANALYTICS_PREFIX": "titan-analytics-v1",
            "ANALYTICS_KAFKA": "127.0.0.1:19092",
            "ANALYTICS_CLICKHOUSE": "http://127.0.0.1:18123",
            "ANALYTICS_USER": "analytics",
            "KAFKA_BOOTSTRAP_SERVERS": "127.0.0.1:19092",
            "REDIS_HOST": "127.0.0.1",
            "REDIS_PORT": "16379",
            "TITAN_MANAGED_ENVIRONMENT": "true",
        })

    def infrastructure(self):
        self.run("./dev/prepare.sh")
        self.run("./dev/services.sh", "up", "-d", "--wait")
        if "redis" in self.features:
            self.run("./dev/services.sh", "--profile", "redis", "up", "-d", "--wait", "redis")
        if "kafka" in self.features and "analytics" not in self.features:
            self.run("./dev/kafka/start.sh")
        if "analytics" in self.features:
            self.run("./dev/analytics/start.sh")
        if "logs" in self.features:
            if not self.args.dry_run:
                (RUNTIME / "app.log").touch(exist_ok=True)
            self.run("./dev/observability/start.sh")

    def start_background(self, lock):
        """잠금을 감독 프로세스에 넘깁니다. 터미널과 입출력·세션을 분리합니다."""
        ready = RUNTIME / "environment.ready"
        ready.unlink(missing_ok=True)
        self.env["TITAN_READY_FILE"] = str(ready)
        log_path = RUNTIME / "environment.log"
        command = [sys.executable, str(ROOT / "dev/environment.py"), "up",
                   "--profile", self.args.profile, "--with", self.args.with_features,
                   "--supervisor-fd", str(lock.fileno())]
        with log_path.open("a") as output:
            process = subprocess.Popen(
                command, cwd=ROOT, env=self.env, stdin=subprocess.DEVNULL,
                stdout=output, stderr=subprocess.STDOUT, start_new_session=True,
                pass_fds=(lock.fileno(),))
        print("백그라운드에서 준비 중입니다. 로그: " + str(log_path), flush=True)
        print("이 터미널을 닫아도 준비와 실행은 계속됩니다.", flush=True)
        for _ in range(900):
            if process.poll() is not None:
                raise ValueError("시작 실패. dev/runtime/environment.log를 확인하세요.")
            if ready.exists():
                print("개발 환경 준비 완료: https://localhost:18443/trade", flush=True)
                print("종료: ./dev/env.sh stop --profile full", flush=True)
                return
            time.sleep(1)
        raise ValueError("준비 확인 시간이 지났습니다. 백그라운드 실행은 유지됩니다. "
                         "status와 dev/runtime/environment.log를 확인하세요.")

    def up(self):
        # 실행 중인 앱의 JAR를 덮어쓰거나 다른 프로세스를 종료하지 않습니다.
        if not self.args.dry_run:
            for port in (18443, 18445):
                with socket.socket() as sock:
                    try:
                        sock.bind(("127.0.0.1", port))
                    except OSError as error:
                        raise ValueError(f"포트 {port} 사용 중. 기존 앱을 정상 종료한 뒤 다시 실행하세요.") from error
        self.infrastructure()
        commands = []
        if "analytics" in self.features:
            executable = "modules/analytics-example/build/install/analytics-example/bin/analytics-example"
            commands.extend([("streams", [executable, "streams"]), ("sink", [executable, "sink"])])
        commands.append(("app", ["./dev/start.sh"]))
        if "data" in self.features:
            commands.append(("data-maintenance", [sys.executable, "dev/data/maintenance.py", "--loop"]))
        if self.args.dry_run:
            for _, command in commands:
                self.run(*command)
            return
        children = []
        handles = []
        control_path = RUNTIME / "environment.sock"
        control = socket.socket(socket.AF_UNIX)
        try:
            control_path.unlink(missing_ok=True)
            control.bind(str(control_path))
            os.chmod(control_path, 0o600)
            control.listen(1)
            control.settimeout(1)
            for name, command in commands:
                output = None
                if name != "app":
                    folder = RUNTIME / "analytics-logs"
                    folder.mkdir(exist_ok=True)
                    output = (folder / (name + ".json")).open("a")
                    handles.append(output)
                process = subprocess.Popen(command, cwd=ROOT, env=self.env,
                                           stdout=output, stderr=subprocess.STDOUT,
                                           start_new_session=True)
                children.append((name, process))
            print("앱 준비 중입니다. 종료: ./dev/env.sh stop --profile full", flush=True)
            while True:
                for name, process in children:
                    if process.poll() is not None:
                        raise ValueError(f"{name} 프로세스가 종료되었습니다 (exit={process.returncode}). 로그를 확인하세요.")
                try:
                    connection, _ = control.accept()
                except socket.timeout:
                    continue
                with connection:
                    connection.settimeout(2)
                    request = connection.recv(16)
                    if request == b"stop":
                        print("통합 실행기의 종료 요청을 받았습니다.", flush=True)
                        return
                    if request == b"status":
                        states = {name: "running" if process.poll() is None else "stopped"
                                  for name, process in children}
                        connection.sendall(json.dumps(states).encode())
        finally:
            # 이번 명령에서 만든 자식 프로세스 그룹만 종료합니다.
            for _, process in reversed(children):
                if process.poll() is None:
                    try:
                        os.killpg(process.pid, signal.SIGTERM)
                    except ProcessLookupError:
                        pass  # 종료 상태 확인과 신호 사이에 이미 종료된 경우입니다.
            for _, process in children:
                try:
                    process.wait(timeout=45)
                except subprocess.TimeoutExpired:
                    print(f"종료 대기 초과: PID {process.pid}. 강제 종료하지 않았습니다.", file=sys.stderr)
            for handle in handles:
                handle.close()
            control.close()
            control_path.unlink(missing_ok=True)
            (RUNTIME / "environment.ready").unlink(missing_ok=True)

    def stop_application(self):
        """PID를 추측하지 않고 이 저장소의 실행기에만 종료를 요청합니다."""
        if self.args.dry_run:
            print("→ 이 저장소의 앱·작업자를 정상 종료")
            return
        control_path = RUNTIME / "environment.sock"
        if control_path.exists():
            with socket.socket(socket.AF_UNIX) as control:
                control.settimeout(3)
                try:
                    control.connect(str(control_path))
                    control.sendall(b"stop")
                except ConnectionRefusedError:
                    pass  # 이전 비정상 종료의 소켓인지 아래 파일 잠금으로 확인합니다.
        lock_path = RUNTIME / "environment.lock"
        if not lock_path.exists():
            return
        with lock_path.open("a") as lock:
            for _ in range(60):
                try:
                    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                    return
                except BlockingIOError:
                    time.sleep(1)
        raise ValueError("앱 준비 또는 종료가 진행 중입니다. 컨테이너를 중지하지 않았습니다. "
                         "dev/runtime/environment.log를 확인하고 준비 후 stop을 다시 실행하세요.")

    def application_status(self):
        if self.args.dry_run:
            print("→ 앱·작업자 상태와 HTTPS 준비 상태 확인")
            return
        try:
            with socket.socket(socket.AF_UNIX) as control:
                control.settimeout(3)
                control.connect(str(RUNTIME / "environment.sock"))
                control.sendall(b"status")
                print("로컬 프로세스:", control.recv(4096).decode())
        except (OSError, TimeoutError):
            print("통합 실행기: 연결되지 않음 (준비 중 또는 종료 상태)")
        try:
            import ssl
            from urllib.request import urlopen
            tls = ssl.create_default_context(cafile=RUNTIME / "certs/localhost.crt")
            with urlopen("https://localhost:18443/actuator/health/readiness", context=tls, timeout=5) as response:
                print("앱 준비 상태:", json.loads(response.read())["status"])
        except (OSError, ValueError):
            print("앱 준비 상태: 아직 확인되지 않음")

    def compose_groups(self):
        groups = [["./dev/services.sh", "--profile", "redis", "--profile", "kafka"]]
        if "logs" in self.features:
            groups.append(["./dev/observability/services.sh"])
        if "analytics" in self.features:
            groups.append(["docker", "compose", "-f", "dev/analytics/compose.yml"])
        if "data" in self.features and (self.args.dry_run or (RUNTIME / "data/compose.env").exists()):
            groups.insert(0, ["docker", "compose", "--env-file", "dev/runtime/data/compose.env", "-f", "dev/data/compose.yml"])
        return groups


def main():
    parser = argparse.ArgumentParser(description="Titan 로컬 환경: 기본 또는 전체 구성을 한 명령으로 실행")
    parser.add_argument("command", choices=["doctor", "up", "infra", "status", "stop", "logs", "verify"])
    parser.add_argument("--profile", choices=["base", "full"], default="base")
    parser.add_argument("--with", dest="with_features", default="", help="추가 기능: redis,kafka,logs,analytics,data")
    parser.add_argument("--dry-run", action="store_true", help="실행 계획만 표시 (데이터 변경 없음)")
    parser.add_argument("--supervisor-fd", type=int, help=argparse.SUPPRESS)
    args = parser.parse_args()
    manager = Environment(args)
    if args.supervisor_fd is not None:
        # 부모가 획득한 같은 잠금을 유지합니다. 자식 앱에는 이 FD를 전달하지 않습니다.
        with os.fdopen(args.supervisor_fd, "a"):
            try:
                manager.up()
            finally:
                (RUNTIME / "environment.ready").unlink(missing_ok=True)
        return
    if args.command == "doctor":
        manager.doctor()
        return
    if args.command in ("up", "infra") and not args.dry_run:
        manager.doctor()
    if args.command != "up":
        manager.configure()
    if args.command == "up":
        if args.dry_run:
            manager.up()
        else:
            RUNTIME.mkdir(parents=True, exist_ok=True)
            with (RUNTIME / "environment.lock").open("a") as lock:
                try:
                    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                except BlockingIOError as error:
                    raise ValueError("이 저장소의 통합 실행기가 이미 실행 중입니다.") from error
                manager.configure()
                manager.start_background(lock)
    elif args.command == "infra":
        manager.infrastructure()
        print("인프라 준비 완료. 앱·분석 작업자는 실행하지 않았습니다. 전체 실행: ./dev/env.sh up --profile full")
    elif args.command == "verify":
        manager.run("python3", "dev/environment_verify.py", "--features", ",".join(sorted(manager.features)))
    else:
        if args.command == "stop":
            manager.stop_application()
        action = {"status": ["ps", "--all"], "stop": ["stop"], "logs": ["logs", "--tail", "80"]}[args.command]
        for group in manager.compose_groups():
            services = []
            if args.command == "stop" and group[0] == "./dev/services.sh":
                services = ["postgres", "keycloak"] + sorted(manager.features & {"redis", "kafka"})
            manager.run(*group, *action, *services)
        if args.command == "status":
            manager.application_status()
        if args.command == "stop":
            print("이 저장소의 앱·작업자와 선택한 컨테이너를 중지했습니다. 데이터는 보존됩니다.")


if __name__ == "__main__":
    os.umask(0o077)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    try:
        main()
    except KeyboardInterrupt:
        print("명령 대기를 중단했습니다. 백그라운드 앱 종료: ./dev/env.sh stop --profile full")
        sys.exit(130)
    except (ValueError, OSError, subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        print(f"환경 구성 중단: {error}", file=sys.stderr)
        sys.exit(1)
