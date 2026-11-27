"""로컬 개발 환경의 단일 진입점. 비밀과 Docker 데이터는 삭제하지 않습니다."""
import argparse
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
FEATURES = {"redis", "kafka", "logs", "analytics"}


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
    if not env.get("JAVA_HOME") and sys.platform == "darwin":
        result = subprocess.run(["/usr/libexec/java_home", "-v", "25"],
                                capture_output=True, text=True)
        if result.returncode == 0:
            env["JAVA_HOME"] = result.stdout.strip()
    if env.get("JAVA_HOME"):
        env["PATH"] = env["JAVA_HOME"] + "/bin:" + env.get("PATH", "")
    return env


class Environment:
    def __init__(self, args):
        self.args = args
        self.features = selected_features(args.profile, args.with_features)
        self.env = java_environment()

    def run(self, *command, **kwargs):
        print("→ " + " ".join(command), flush=True)
        if not self.args.dry_run:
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
        self.run("docker", "compose", "version")
        self.run("docker", "info", "--format", "Docker: {{.ServerVersion}} / memory: {{.MemTotal}} bytes")
        if self.args.profile == "full" and not self.args.dry_run:
            memory = subprocess.check_output(["docker", "info", "--format", "{{.MemTotal}}"],
                                             env=self.env, text=True)
            if int(memory.strip()) < 12 * 1024 ** 3:
                raise ValueError("full 구성은 Docker 메모리 12GB 이상이 필요합니다. Docker Desktop의 Resources > Memory를 늘리거나 base 구성을 사용하세요.")
        print("필수 도구 확인 완료. full 구성은 Docker 메모리 12GB 이상을 권장합니다.")

    def configure(self):
        if self.args.dry_run:
            return
        RUNTIME.mkdir(parents=True, exist_ok=True)
        if "analytics" in self.features:
            path = RUNTIME / "environment-secrets.json"
            if self.args.command in ("status", "logs", "stop"):
                if path.exists():
                    self.env.update(json.loads(path.read_text()))
                self.env.setdefault("ANALYTICS_PASSWORD", "not-configured")
                return
            if not path.exists():
                # 새 파일만 생성합니다. 이미 있는 암호/고객 가명 키는 교체하지 않습니다.
                with path.open("x") as stream:
                    os.chmod(path, 0o600)
                    json.dump({key: self.env.get(key) or secrets.token_hex(32)
                               for key in ("ANALYTICS_PASSWORD", "ANALYTICS_SUBJECT_KEY")}, stream)
            self.env.update(json.loads(path.read_text()))
        self.env.update({
            "KAFKA_ENABLED": str("kafka" in self.features).lower(),
            "MARKET_REDIS_ENABLED": str("redis" in self.features).lower(),
            "ANALYTICS_ENABLED": str("analytics" in self.features).lower(),
            "TITAN_CAPTURE_ANALYTICS": str("analytics" in self.features).lower(),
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
        if self.args.dry_run:
            for _, command in commands:
                self.run(*command)
            return
        children = []
        handles = []
        try:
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
            print("앱 준비 중입니다. 준비 완료 메시지를 기다리세요. 종료: Ctrl+C", flush=True)
            while True:
                for name, process in children:
                    if process.poll() is not None:
                        raise ValueError(f"{name} 프로세스가 종료되었습니다 (exit={process.returncode}). 로그를 확인하세요.")
                time.sleep(1)
        finally:
            # 이번 명령에서 만든 자식 프로세스 그룹만 종료합니다.
            for _, process in reversed(children):
                if process.poll() is None:
                    os.killpg(process.pid, signal.SIGTERM)
            for _, process in children:
                try:
                    process.wait(timeout=45)
                except subprocess.TimeoutExpired:
                    print(f"종료 대기 초과: PID {process.pid}. 강제 종료하지 않았습니다.", file=sys.stderr)
            for handle in handles:
                handle.close()

    def compose_groups(self):
        groups = [["./dev/services.sh", "--profile", "redis", "--profile", "kafka"]]
        if "logs" in self.features:
            groups.append(["./dev/observability/services.sh"])
        if "analytics" in self.features:
            groups.append(["docker", "compose", "-f", "dev/analytics/compose.yml"])
        return groups


def main():
    parser = argparse.ArgumentParser(description="Titan 로컬 환경: 기본 또는 전체 구성을 한 명령으로 실행")
    parser.add_argument("command", choices=["doctor", "up", "infra", "status", "stop", "logs"])
    parser.add_argument("--profile", choices=["base", "full"], default="base")
    parser.add_argument("--with", dest="with_features", default="", help="추가 기능: redis,kafka,logs,analytics")
    parser.add_argument("--dry-run", action="store_true", help="실행 계획만 표시 (데이터 변경 없음)")
    args = parser.parse_args()
    manager = Environment(args)
    if args.command == "doctor":
        manager.doctor()
        return
    if args.command in ("up", "infra") and not args.dry_run:
        manager.doctor()
    manager.configure()
    if args.command == "up":
        manager.up()
    elif args.command == "infra":
        manager.infrastructure()
        print("인프라 준비 완료. 앱·분석 작업자는 실행하지 않았습니다. 전체 실행: ./dev/env.sh up --profile full")
    else:
        action = {"status": ["ps", "--all"], "stop": ["stop"], "logs": ["logs", "--tail", "80"]}[args.command]
        for group in manager.compose_groups():
            services = []
            if args.command == "stop" and group[0] == "./dev/services.sh":
                services = ["postgres", "keycloak"] + sorted(manager.features & {"redis", "kafka"})
            manager.run(*group, *action, *services)
        if args.command == "status":
            print("컨테이너 상태입니다. 앱/작업자 준비 상태는 별도로 확인하세요: https://localhost:18443/actuator/health/readiness")
        if args.command == "stop":
            print("선택한 컨테이너를 중지했습니다. 데이터는 보존됩니다. 앱 실행 터미널은 먼저 Ctrl+C로 종료하세요.")


if __name__ == "__main__":
    os.umask(0o077)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    try:
        main()
    except KeyboardInterrupt:
        print("앱·작업자 종료. 컨테이너 종료: ./dev/env.sh stop --profile full")
        sys.exit(130)
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f"환경 구성 중단: {error}", file=sys.stderr)
        sys.exit(1)
