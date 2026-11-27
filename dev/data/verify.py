#!/usr/bin/env python3
"""Create four disposable DBs and test delivery, paging, replica lag and DB outages."""
import json
import os
from pathlib import Path
import subprocess
import socket
import sys
import time
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from environment import java_environment
from control import ROOT, run


def main():
    token = uuid.uuid4().hex[:10]
    network = "titan-history-test-" + token
    names = []
    folder = ROOT / "dev/runtime/data-tests" / token
    folder.mkdir(parents=True)
    env = java_environment()
    password = "isolated-history-only"

    def execute(name, statement):
        return run(
            [
                "docker",
                "exec",
                "-i",
                name,
                "psql",
                "-XqAt",
                "-U",
                "titan",
                "-d",
                "titan_test",
                "-v",
                "ON_ERROR_STOP=1",
            ],
            statement=statement,
        )

    def ready(name):
        for _ in range(90):
            try:
                run(
                    [
                        "docker",
                        "exec",
                        name,
                        "pg_isready",
                        "-U",
                        "titan",
                        "-d",
                        "titan_test",
                    ]
                )
                return
            except RuntimeError:
                time.sleep(1)
        raise RuntimeError("Test DB not ready: " + name)

    def port_binding():
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            return "127.0.0.1:" + str(sock.getsockname()[1]) + ":5432"

    try:
        run(
            [
                "docker",
                "network",
                "create",
                "--label",
                "titan.history.test=" + token,
                network,
            ]
        )
        for alias in ("primary", "shard0", "shard1"):
            name = network + "-" + alias
            run(
                [
                    "docker",
                    "create",
                    "--name",
                    name,
                    "--label",
                    "titan.history.test=" + token,
                    "--network",
                    network,
                    "--network-alias",
                    alias,
                    "--memory",
                    "512m",
                    "-p",
                    port_binding(),
                    "-e",
                    "POSTGRES_USER=titan",
                    "-e",
                    "POSTGRES_DB=titan_test",
                    "-e",
                    "POSTGRES_PASSWORD=" + password,
                    "postgres:18.1",
                    "-c",
                    "shared_buffers=64MB",
                    "-c",
                    "max_connections=60",
                ]
            )
            names.append(name)
            run(["docker", "start", name])
            ready(name)
        primary = names[0]
        run(
            [
                "docker",
                "exec",
                primary,
                "bash",
                "-c",
                'echo "host replication titan samenet scram-sha-256" >> "$PGDATA/pg_hba.conf"',
            ]
        )
        execute(primary, "SELECT pg_reload_conf()")
        replica = network + "-replica"
        run(
            [
                "docker",
                "create",
                "--name",
                replica,
                "--label",
                "titan.history.test=" + token,
                "--network",
                network,
                "--memory",
                "512m",
                "-p",
                port_binding(),
                "-e",
                "PGPASSWORD=" + password,
                "postgres:18.1",
                "bash",
                "-c",
                'install -d -m 700 -o postgres -g postgres "$PGDATA"; '
                'gosu postgres pg_basebackup -h primary -U titan -D "$PGDATA" -R -X stream; '
                'exec gosu postgres postgres -D "$PGDATA" -c shared_buffers=64MB',
            ]
        )
        names.append(replica)
        run(["docker", "start", replica])
        ready(replica)
        for index, name in enumerate(names[1:3]):
            execute(
                name,
                (ROOT / "dev/data/shard.sql").read_text()
                + f"\nINSERT INTO history.node_identity VALUES(1,'customer-v1-2',{index},2); CREATE TABLE history.trades_test PARTITION OF history.customer_trades DEFAULT;",
            )

        def url(name):
            port = run(["docker", "port", name, "5432/tcp"]).rsplit(":", 1)[1]
            return f"jdbc:postgresql://127.0.0.1:{port}/titan_test"

        env.update(
            TEST_DB_URL=url(primary),
            TEST_DB_USER="titan",
            TEST_DB_PASSWORD=password,
            HISTORY_REPLICA_URL=url(replica),
            HISTORY_SHARD_URLS=",".join(url(n) for n in names[1:3]),
            HISTORY_DB_USER="titan",
            HISTORY_DB_PASSWORD=password,
            HISTORY_TEST_REPLICA=replica,
            HISTORY_TEST_SHARD=names[1],
            HISTORY_TEST_TOKEN=token,
        )
        with (folder / "test.log").open("w") as log:
            result = subprocess.run(
                [
                    "./gradlew",
                    "historyDatabaseTest",
                    "--tests",
                    "*LargeHistoryDatabaseTest",
                    "--no-daemon",
                    "--rerun-tasks",
                ],
                cwd=ROOT,
                env=env,
                stdout=log,
                stderr=subprocess.STDOUT,
                timeout=900,
            )
        (folder / "result.json").write_text(
            json.dumps({"exit": result.returncode}) + "\n"
        )
        if result.returncode:
            raise RuntimeError("History checks failed; see " + str(folder / "test.log"))
        print("History database checks PASS: " + str(folder))
    finally:
        for name in reversed(names):
            if (
                run(
                    [
                        "docker",
                        "inspect",
                        "--format",
                        '{{index .Config.Labels "titan.history.test"}}',
                        name,
                    ]
                )
                != token
            ):
                raise RuntimeError("Test container ownership mismatch")
            run(["docker", "rm", "-f", "-v", name])
        run(["docker", "network", "rm", network])


if __name__ == "__main__":
    main()
