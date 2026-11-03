#!/usr/bin/env python3
"""이번 실행 전용 Kafka·DB에서 결과 전달을 확인하고 만든 컨테이너만 삭제합니다."""
import os
from pathlib import Path
import socket
import subprocess
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]


def run(*args):
    result = subprocess.run(args, cwd=ROOT, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, timeout=90)
    if result.returncode:
        raise RuntimeError(result.stdout.strip())
    return result.stdout.strip()


def main():
    token = uuid.uuid4().hex[:12]
    names = []
    env = os.environ.copy()
    output = ROOT / "dev/runtime/kafka-verification"
    output.mkdir(parents=True, exist_ok=True)
    try:
        db = f"titan-kafka-db-{token}"
        run("docker", "create", "--name", db, "--memory", "512m", "--cpus", "2",
            "-p", "127.0.0.1::5432", "-e", "POSTGRES_USER=titan", "-e", "POSTGRES_DB=titan_test",
            "-e", "POSTGRES_PASSWORD=isolated-test-only", "postgres:18.1")
        names.append(db)
        run("docker", "start", db)
        port = run("docker", "port", db, "5432/tcp").rsplit(":", 1)[1]
        env.update(TEST_DB_URL=f"jdbc:postgresql://127.0.0.1:{port}/titan_test",
                   TEST_DB_USER="titan", TEST_DB_PASSWORD="isolated-test-only")
        broker = f"titan-kafka-broker-{token}"
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            kafka_port = reservation.getsockname()[1]
        settings = {
            "KAFKA_NODE_ID": "1", "KAFKA_PROCESS_ROLES": "broker,controller",
            "KAFKA_LISTENERS": "EXTERNAL://:9092,INTERNAL://:19093,CONTROLLER://:9093",
            "KAFKA_ADVERTISED_LISTENERS": f"EXTERNAL://127.0.0.1:{kafka_port},INTERNAL://localhost:19093",
            "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP": "EXTERNAL:PLAINTEXT,INTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT",
            "KAFKA_INTER_BROKER_LISTENER_NAME": "INTERNAL", "KAFKA_CONTROLLER_LISTENER_NAMES": "CONTROLLER",
            "KAFKA_CONTROLLER_QUORUM_VOTERS": "1@localhost:9093", "CLUSTER_ID": "MkU3OEVBNTcwNTJENDM2Qk",
            "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR": "1", "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR": "1",
            "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR": "1", "KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS": "0",
            "KAFKA_AUTO_CREATE_TOPICS_ENABLE": "false", "KAFKA_LOG_DIRS": "/var/lib/kafka/data",
            "KAFKA_HEAP_OPTS": "-Xms256m -Xmx512m",
        }
        arguments = []
        for key, value in settings.items():
            arguments += ["-e", f"{key}={value}"]
        run("docker", "create", "--name", broker, "--memory", "1g", "--cpus", "2",
            "-p", f"127.0.0.1:{kafka_port}:9092", *arguments, "mirror.gcr.io/apache/kafka:4.1.1")
        names.append(broker)
        run("docker", "start", broker)
        env["TEST_KAFKA_BOOTSTRAP"] = f"127.0.0.1:{kafka_port}"
        for _ in range(30):
            try:
                run("docker", "exec", broker, "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "localhost:19093", "--list")
                break
            except RuntimeError:
                time.sleep(1)
        else:
            raise RuntimeError("Kafka 시작 실패: " + run("docker", "logs", "--tail", "30", broker))
        run("docker", "exec", broker, "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "localhost:19093",
            "--create", "--topic", "titan.order-results.v1", "--partitions", "1", "--replication-factor", "1")

        def verify(label, *arguments):
            with (output / f"{label}.log").open("w") as log:
                subprocess.run([str(ROOT / "gradlew"), *arguments, "--console=plain"],
                               cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
            print(f"{label}: passed", flush=True)

        verify("database", "databaseTest", "--tests", "*KafkaOrderDatabaseTest", "--tests", "*KafkaBacklogDatabaseTest", "--tests", "*KafkaIncidentDatabaseTest", "--tests", "*KafkaRetentionDatabaseTest", "--tests", "*TradingEngineDatabaseTest")
        verify("delivery", "kafkaTest", "--tests", "*KafkaOrderIntegrationTest")
        run("docker", "stop", broker)
        env["TEST_KAFKA_DOWN"] = "true"
        verify("outage", "kafkaTest", "--tests", "*KafkaOrderOutageTest")
    finally:
        for name in reversed(names):
            subprocess.run(["docker", "rm", "-f", "-v", name], stdout=subprocess.DEVNULL, check=True)


if __name__ == "__main__":
    main()
