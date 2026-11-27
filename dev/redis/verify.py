#!/usr/bin/env python3
"""이번 실행 전용 Redis·PostgreSQL만 만들고 캐시 동작을 검증한 뒤 삭제합니다."""
import os
from pathlib import Path
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]


def run(*args):
    try:
        return subprocess.check_output(args, cwd=ROOT, text=True, stderr=subprocess.STDOUT).strip()
    except subprocess.CalledProcessError as error:
        raise RuntimeError(error.output.strip()) from error


def main():
    token = uuid.uuid4().hex[:12]
    names = []
    env = os.environ.copy()
    output = ROOT / "dev/runtime/redis-verification"
    output.mkdir(parents=True, exist_ok=True)
    try:
        for kind, image, port, options in [
            ("redis", "public.ecr.aws/docker/library/redis:8.2.3", 6379, []),
            ("postgres", "postgres:18.1", 5432,
             ["-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
              "-e", "POSTGRES_PASSWORD=isolated-test-only"]),
        ]:
            name = f"titan-redis-check-{kind}-{token}"
            run("docker", "create", "--name", name, "--memory", "512m", "--cpus", "2",
                "-p", f"127.0.0.1::{port}", *options, image,
                *(["redis-server", "--save", "", "--appendonly", "no"] if kind == "redis" else []))
            names.append(name)
            run("docker", "start", name)
            for _ in range(60):
                try:
                    if kind == "redis":
                        assert run("docker", "exec", name, "redis-cli", "ping") == "PONG"
                    else:
                        run("docker", "exec", name, "pg_isready", "-U", "titan", "-d", "titan_test")
                    break
                except (RuntimeError, AssertionError):
                    time.sleep(1)
            else:
                raise TimeoutError(f"{kind} 시작 실패")
            mapped = run("docker", "port", name, f"{port}/tcp").rsplit(":", 1)[1]
            if kind == "redis":
                env["TEST_REDIS_PORT"] = mapped
            else:
                env.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{mapped}/titan_test",
                           TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only")
        for label, arguments in [
            ("redis", ["redisTest", "--tests", "*RedisMarketSnapshotIntegrationTest"]),
            ("database", ["databaseTest", "--tests", "*MarketSnapshotDatabaseTest",
                          "--tests", "*RedisMarketSnapshotDatabaseTest"]),
        ]:
            with (output / f"{label}.log").open("w") as log:
                subprocess.run([str(ROOT / "gradlew"), *arguments, "--console=plain"],
                               cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
            print(f"{label}: passed", flush=True)
        run("docker", "stop", names[0])
        env["TEST_REDIS_DOWN"] = "true"
        with (output / "outage.log").open("w") as log:
            subprocess.run([str(ROOT / "gradlew"), "redisTest", "--tests", "*RedisMarketSnapshotOutageTest", "--console=plain"],
                           cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        print("stopped Redis fallback: passed", flush=True)
    finally:
        for name in reversed(names):
            subprocess.run(["docker", "rm", "-f", "-v", name], stdout=subprocess.DEVNULL, check=True)


if __name__ == "__main__":
    main()
