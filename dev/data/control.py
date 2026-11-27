#!/usr/bin/env python3
"""Local large-data infrastructure. Secrets stay in ignored mode-600 files."""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import secrets
import shlex
import subprocess
import time

ROOT = Path(__file__).resolve().parents[2]
RUNTIME = ROOT / "dev/runtime/data"
TOPOLOGY = "customer-v1-2"


def run(command, *, statement=None, timeout=300):
    result = subprocess.run(
        command,
        cwd=ROOT,
        input=statement,
        capture_output=True,
        text=True,
        timeout=timeout,
    )
    if result.returncode:
        # Never echo full generated SQL or environment variables.
        raise RuntimeError(
            "Command failed: "
            + " ".join(command[:3])
            + "; "
            + "\n".join(
                line
                for line in result.stderr.splitlines()
                if "ERROR:" in line or "FATAL:" in line
            )[:500]
        )
    return result.stdout.strip()


def compose(*args):
    return [
        "docker",
        "compose",
        "--env-file",
        str(RUNTIME / "compose.env"),
        "-f",
        str(ROOT / "dev/data/compose.yml"),
        *args,
    ]


def sql(statement, node="primary"):
    if node == "primary":
        command = [
            "./dev/services.sh",
            "exec",
            "-T",
            "postgres",
            "psql",
            "-X",
            "-qAt",
            "-U",
            "titan_demo",
            "-d",
            "titan_demo",
            "-v",
            "ON_ERROR_STOP=1",
        ]
    else:
        user, database = (
            ("titan_demo", "titan_demo")
            if node == "replica"
            else ("history_owner", "history")
        )
        command = compose(
            "exec",
            "-T",
            node,
            "psql",
            "-X",
            "-qAt",
            "-U",
            user,
            "-d",
            database,
            "-v",
            "ON_ERROR_STOP=1",
        )
    return run(
        command,
        statement="SET statement_timeout='60s'; SET lock_timeout='3s'; SET timezone='UTC';\n"
        + statement,
    )


def credentials():
    RUNTIME.mkdir(parents=True, exist_ok=True, mode=0o700)
    path = RUNTIME / "secrets.json"
    if not path.exists():
        with path.open("x") as output:
            os.chmod(path, 0o600)
            json.dump(
                {
                    name: secrets.token_hex(32)
                    for name in (
                        "DATA_ADMIN_PASSWORD",
                        "HISTORY_PASSWORD",
                        "REPLICATION_PASSWORD",
                    )
                },
                output,
            )
    values = json.loads(path.read_text())
    with (RUNTIME / "compose.env").open("w") as output:
        os.chmod(output.name, 0o600)
        output.write(
            "\n".join(key + "=" + value for key, value in values.items()) + "\n"
        )
    return values


def prepare():
    values = credentials()
    sql(
        "SELECT 'CREATE ROLE titan_history LOGIN' WHERE NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='titan_history') \\gexec\n"
        "SELECT 'CREATE ROLE titan_replicator LOGIN REPLICATION' WHERE NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='titan_replicator') \\gexec\n"
        "ALTER ROLE titan_history NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '"
        + values["HISTORY_PASSWORD"]
        + "';\n"
        "ALTER ROLE titan_replicator NOSUPERUSER NOCREATEDB NOCREATEROLE REPLICATION PASSWORD '"
        + values["REPLICATION_PASSWORD"]
        + "';\n"
        "GRANT USAGE ON SCHEMA exchange TO titan_history; REVOKE ALL ON ALL TABLES IN SCHEMA exchange FROM titan_history; GRANT SELECT ON exchange.principals,exchange.accounts,exchange.markets,exchange.orders,exchange.trades,exchange.account_trades TO titan_history;\n"
        "SELECT pg_create_physical_replication_slot('titan_read_replica') WHERE NOT EXISTS(SELECT 1 FROM pg_replication_slots WHERE slot_name='titan_read_replica');"
    )
    run(
        [
            "./dev/services.sh",
            "exec",
            "-T",
            "postgres",
            "bash",
            "-c",
            'line="host replication titan_replicator samenet scram-sha-256"; '
            'grep -qFx "$line" "$PGDATA/pg_hba.conf" || printf "%s\\n" "$line" >> "$PGDATA/pg_hba.conf"',
        ]
    )
    sql("SELECT pg_reload_conf();")
    if (
        sql(
            "SELECT coalesce(wal_status,'unknown') FROM pg_replication_slots WHERE slot_name='titan_read_replica'"
        )
        == "lost"
    ):
        raise RuntimeError(
            "Replica WAL slot expired. Follow replica rebuild instructions; existing data was not deleted."
        )
    print("Starting physical read replica and two history shards", flush=True)
    run(compose("up", "-d", "--wait"), timeout=600)
    existing = sql("SELECT topology FROM exchange.history_topology WHERE id=1")
    if existing and existing != TOPOLOGY:
        raise RuntimeError(
            "Topology differs; do not change shard mapping without rebuilding history"
        )
    sql(
        "INSERT INTO exchange.history_topology(id,topology) VALUES(1,'"
        + TOPOLOGY
        + "') ON CONFLICT DO NOTHING;"
    )
    for index in range(2):
        node = "shard" + str(index)
        sql((ROOT / "dev/data/shard.sql").read_text(), node)
        identity = sql(
            "SELECT topology||':'||shard_number||':'||shard_count FROM history.node_identity WHERE id=1",
            node,
        )
        expected = TOPOLOGY + ":" + str(index) + ":2"
        if identity and identity != expected:
            raise RuntimeError("Wrong shard identity: " + node)
        if not identity:
            # A newly created/replaced shard must be rebuilt before reads can use it.
            sql(
                "UPDATE exchange.history_topology SET backfill_complete=false WHERE id=1; UPDATE exchange.history_deliveries SET delivered_at=NULL;"
            )
            sql(
                "INSERT INTO history.node_identity VALUES(1,'"
                + TOPOLOGY
                + "',"
                + str(index)
                + ",2)",
                node,
            )
        start = int(
            os.environ.get(
                "PARTITION_START_YEAR", dt.datetime.now(dt.timezone.utc).year
            )
        )
        if not 1900 <= start <= 9994:
            raise ValueError("Invalid partition start year")
        statements = []
        for year in range(start, start + 5):
            for month in range(1, 13):
                end = (
                    dt.date(year + 1, 1, 1)
                    if month == 12
                    else dt.date(year, month + 1, 1)
                )
                statements.append(
                    f"CREATE TABLE IF NOT EXISTS history.trades_{year}_{month:02d} PARTITION OF history.customer_trades FOR VALUES FROM ('{year}-{month:02d}-01') TO ('{end}');"
                )
        sql("\n".join(statements), node)
        sql(
            "SELECT 'CREATE ROLE titan_history LOGIN' WHERE NOT EXISTS(SELECT 1 FROM pg_roles WHERE rolname='titan_history') \\gexec\n"
            "ALTER ROLE titan_history NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD '"
            + values["HISTORY_PASSWORD"]
            + "';\n"
            "GRANT USAGE ON SCHEMA history TO titan_history; GRANT SELECT ON history.node_identity TO titan_history; "
            "GRANT SELECT,INSERT,UPDATE ON history.customer_trades TO titan_history;",
            node,
        )
    backfill()
    # Paths contain only generated secrets. Keep them outside Git and terminal output.
    settings = {
        "HISTORY_REPLICA_URL": "jdbc:postgresql://127.0.0.1:55440/titan_demo",
        "HISTORY_SHARD_URLS": ",".join(
            f"jdbc:postgresql://127.0.0.1:{port}/history" for port in (55441, 55442)
        ),
        "HISTORY_DB_USER": "titan_history",
        "HISTORY_DB_PASSWORD": values["HISTORY_PASSWORD"],
        "HISTORY_TOPOLOGY": TOPOLOGY,
    }
    with (RUNTIME / "app.env").open("w") as output:
        os.chmod(output.name, 0o600)
        output.write(
            "\n".join(
                "export " + key + "=" + shlex.quote(value)
                for key, value in settings.items()
            )
            + "\n"
        )
    print("Data infrastructure ready; history backfill queued", flush=True)


def backfill():
    if sql("SELECT backfill_complete FROM exchange.history_topology WHERE id=1") == "t":
        return
    # One bounded page/transaction; new trades are captured by the trading transaction itself.
    after = ""
    while True:
        result = sql(
            """
            WITH page AS MATERIALIZED (
              SELECT recorded_at,id,command_id FROM exchange.trades
              """
            + after
            + """ ORDER BY recorded_at,id LIMIT 1000
            ), inserted AS (
              INSERT INTO exchange.history_deliveries(recorded_at,trade_id,root_uuid,parent_uuid)
              SELECT p.recorded_at,p.id,c.root_uuid,c.execution_uuid FROM page p
              JOIN exchange.commands c ON c.id=p.command_id
              ON CONFLICT DO NOTHING RETURNING trade_id
            )
            SELECT json_build_object('rows',(SELECT count(*) FROM page),
              'inserted',(SELECT count(*) FROM inserted),
              'missing',(SELECT count(*) FROM page p WHERE NOT EXISTS(SELECT 1 FROM exchange.commands c WHERE c.id=p.command_id)),
              'time',(SELECT recorded_at FROM page ORDER BY recorded_at DESC,id DESC LIMIT 1),
              'id',(SELECT id FROM page ORDER BY recorded_at DESC,id DESC LIMIT 1))::text;
            """
        )
        page = json.loads(result)
        if page["missing"]:
            raise RuntimeError(
                "Trade command missing; history backfill remains disabled"
            )
        if not page["rows"]:
            break
        # Values came from typed DB columns; still quote string literals before reuse.
        timestamp = str(page["time"]).replace("'", "''")
        identifier = str(page["id"]).replace("'", "''")
        after = (
            f"WHERE (recorded_at,id)>('{timestamp}'::timestamptz,'{identifier}'::uuid)"
        )
    sql("UPDATE exchange.history_topology SET backfill_complete=true WHERE id=1;")


def rebuild_replica():
    """Preserve old files in the same volume, then take a fresh base backup."""
    if not (RUNTIME / "compose.env").exists():
        raise RuntimeError("Run prepare first")
    run(compose("stop", "replica"))
    suffix = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    # Only the data service volume is touched. Old copies are retained for deliberate later cleanup.
    script = (
        'set -eu; test ! -e "$PGDATA.saved-'
        + suffix
        + '"; if [ -d "$PGDATA" ]; then mv "$PGDATA" "$PGDATA.saved-'
        + suffix
        + '"; fi; if [ -d /titan-cold/history ]; then mv /titan-cold/history /titan-cold/history.saved-'
        + suffix
        + "; fi"
    )
    run(
        compose(
            "run", "--rm", "--no-deps", "--entrypoint", "bash", "replica", "-c", script
        )
    )
    sql(
        "SELECT pg_drop_replication_slot('titan_read_replica') WHERE EXISTS(SELECT 1 FROM pg_replication_slots WHERE slot_name='titan_read_replica'); SELECT pg_create_physical_replication_slot('titan_read_replica');"
    )
    run(compose("up", "-d", "--wait", "replica"), timeout=600)
    print(
        "Replica rebuilt. Previous files preserved with suffix .saved-" + suffix,
        flush=True,
    )


def status():
    result = {
        "primary": json.loads(
            sql(
                "SELECT json_build_object('size_bytes',pg_database_size(current_database()),'oldest_pending',(SELECT min(recorded_at)::text FROM exchange.history_deliveries WHERE delivered_at IS NULL),'pending', (SELECT count(*) FROM (SELECT 1 FROM exchange.history_deliveries WHERE delivered_at IS NULL LIMIT 10001) p),'replica',(SELECT json_agg(json_build_object('state',state,'replay_lag',replay_lag::text,'lag_bytes',pg_wal_lsn_diff(pg_current_wal_lsn(),replay_lsn))) FROM pg_stat_replication))::text"
            )
        ),
        "shards": [],
    }
    for index in range(2):
        result["shards"].append(
            json.loads(
                sql(
                    "SELECT json_build_object('bytes',pg_database_size(current_database()),'estimated_rows',(SELECT reltuples FROM pg_class WHERE oid='history.customer_trades'::regclass))::text",
                    "shard" + str(index),
                )
            )
        )
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "command",
        choices=["prepare", "stop", "status", "backfill", "rebuild", "replica-rebuild"],
    )
    args = parser.parse_args()
    if args.command == "prepare":
        prepare()
    elif args.command == "stop":
        if (RUNTIME / "compose.env").exists():
            run(compose("stop"))
    elif args.command == "replica-rebuild":
        rebuild_replica()
    elif args.command == "status":
        print(json.dumps(status(), indent=2))
    elif args.command == "backfill":
        backfill()
    elif args.command == "rebuild":
        sql(
            "UPDATE exchange.history_topology SET backfill_complete=false WHERE id=1; UPDATE exchange.history_deliveries SET delivered_at=NULL;"
        )
        backfill()


if __name__ == "__main__":
    main()
