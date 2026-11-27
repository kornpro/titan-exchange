#!/usr/bin/env python3
"""Verify a monthly backup on a separate PostgreSQL before moving attached partitions to cold storage."""
import argparse
from contextlib import contextmanager
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import uuid

from control import ROOT, RUNTIME, run, sql

PARENTS = (
    "trades",
    "account_trades",
    "ledger_transactions",
    "ledger_entries",
    "transaction_events",
    "admin_audit_logs",
)
PRIMARY = ["./dev/services.sh", "exec", "-T", "postgres"]


def month_tables(month):
    if not re.fullmatch(r"\d{4}-\d{2}", month):
        raise ValueError("Month must be YYYY-MM")
    first = dt.date.fromisoformat(month + "-01")
    if first >= dt.datetime.now(dt.timezone.utc).date().replace(day=1):
        raise ValueError("Only completed UTC months can be archived")
    return [name + "_" + month.replace("-", "_") for name in PARENTS]


@contextmanager
def snapshot():
    command = PRIMARY + [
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
    process = subprocess.Popen(
        command,
        cwd=ROOT,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        bufsize=1,
    )
    try:
        process.stdin.write(
            "BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT pg_try_advisory_lock(71009,1); SELECT pg_export_snapshot();\n"
        )
        process.stdin.flush()
        if process.stdout.readline().strip() != "t":
            raise RuntimeError("Another archive operation is running")
        identifier = process.stdout.readline().strip()
        if not re.fullmatch(r"[0-9A-F-]+", identifier):
            raise RuntimeError("Snapshot creation failed")
        yield identifier
    finally:
        if process.poll() is None:
            process.stdin.write("ROLLBACK;\n\\q\n")
            process.stdin.flush()
        process.communicate(timeout=30)


def digest(command, statement):
    # Stream bytes rather than loading an entire partition into memory.
    process = subprocess.Popen(
        command,
        cwd=ROOT,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    process.stdin.write(statement.encode())
    process.stdin.close()
    checksum = hashlib.sha256()
    for block in iter(lambda: process.stdout.read(1024 * 1024), b""):
        checksum.update(block)
    error = process.stderr.read()
    if process.wait(timeout=30):
        raise RuntimeError("Partition checksum failed: " + error.decode()[:200])
    return checksum.hexdigest()


def primary_key(table):
    # Every table has a PK; ordered JSON preserves every column, including exact decimal text.
    pk = sql(
        "SELECT string_agg(quote_ident(a.attname),',' ORDER BY k.n) FROM pg_index i "
        "CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY k(num,n) "
        "JOIN pg_attribute a ON a.attrelid=i.indrelid AND a.attnum=k.num "
        "WHERE i.indrelid='exchange." + table + "'::regclass AND i.indisprimary"
    )
    if not pk:
        raise RuntimeError("Partition PK missing")
    return pk


def row_hash(table, command, pk, snapshot_id=None):
    if not re.fullmatch(r"[a-z_][a-z0-9_]*(,[a-z_][a-z0-9_]*)*", pk):
        raise ValueError("Unexpected primary key columns")
    prefix = "BEGIN ISOLATION LEVEL REPEATABLE READ; "
    if snapshot_id:
        prefix += "SET TRANSACTION SNAPSHOT '" + snapshot_id + "'; "
    statement = (
        prefix
        + "SET LOCAL timezone='UTC'; SET LOCAL statement_timeout='10min'; COPY (SELECT row_to_json(t)::text FROM exchange."
        + table
        + " t ORDER BY "
        + pk
        + ") TO STDOUT; COMMIT;"
    )
    return digest(command, statement)


def file_hash(path):
    with path.open("rb") as source:
        checksum = hashlib.sha256()
        for block in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(block)
        return checksum.hexdigest()


def verify(directory, *, keep=False):
    directory = Path(directory).resolve()
    manifest = json.loads((directory / "manifest.json").read_text())
    tables = month_tables(manifest["month"])
    if sorted(manifest["row_hashes"]) != sorted(tables):
        raise ValueError("Archive table manifest differs")
    for name in ("schema.dump", "data.dump"):
        if file_hash(directory / name) != manifest["files"][name]:
            raise ValueError("Backup checksum mismatch: " + name)
    token = uuid.uuid4().hex[:12]
    container = "titan-archive-verify-" + token
    created = False
    try:
        run(
            [
                "docker",
                "create",
                "--name",
                container,
                "--label",
                "titan.archive=" + token,
                "--memory",
                "768m",
                "-e",
                "POSTGRES_USER=verifier",
                "-e",
                "POSTGRES_DB=archive_check",
                "-e",
                "POSTGRES_PASSWORD=isolated-archive-only",
                "postgres:18.1",
            ]
        )
        created = True
        run(["docker", "start", container])
        for _ in range(60):
            try:
                run(
                    [
                        "docker",
                        "exec",
                        container,
                        "pg_isready",
                        "-U",
                        "verifier",
                        "-d",
                        "archive_check",
                    ]
                )
                break
            except RuntimeError:
                time.sleep(1)
        else:
            raise RuntimeError("Archive verification database unavailable")
        for name in ("schema.dump", "data.dump"):
            run(["docker", "cp", str(directory / name), container + ":/tmp/" + name])
            run(
                [
                    "docker",
                    "exec",
                    container,
                    "pg_restore",
                    "-U",
                    "verifier",
                    "-d",
                    "archive_check",
                    "--exit-on-error",
                    "--no-owner",
                    "--no-acl",
                    "--no-tablespaces",
                    *(["--disable-triggers"] if name == "data.dump" else []),
                    "/tmp/" + name,
                ],
                timeout=900,
            )
        command = [
            "docker",
            "exec",
            "-i",
            container,
            "psql",
            "-X",
            "-qAt",
            "-U",
            "verifier",
            "-d",
            "archive_check",
            "-v",
            "ON_ERROR_STOP=1",
        ]
        for table in tables:
            actual = row_hash(table, command, manifest["primary_keys"][table])
            if actual != manifest["row_hashes"][table]:
                raise RuntimeError("Restored rows differ: " + table)
        manifest["verified_at"] = dt.datetime.now(dt.timezone.utc).isoformat()
        (directory / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
        print("Archive restore and ordered row checksums: PASS", flush=True)
        if keep:
            print("Restored database container: " + container, flush=True)
            created = False
        return manifest
    finally:
        if created:
            owner = run(
                [
                    "docker",
                    "inspect",
                    "--format",
                    '{{index .Config.Labels "titan.archive"}}',
                    container,
                ]
            )
            if owner != token:
                raise RuntimeError("Archive container ownership mismatch")
            run(["docker", "rm", "-f", "-v", container])


def move(month, destination):
    tables = month_tables(month)
    if destination == "titan_history_cold":
        sql(
            "SELECT 'CREATE TABLESPACE titan_history_cold LOCATION ''/titan-cold/history''' WHERE NOT EXISTS(SELECT 1 FROM pg_tablespace WHERE spcname='titan_history_cold') \\gexec"
        )
    for table in tables:
        # Keep PARTITION OF attached: parent queries, reference checks and customer links still work.
        sql("ALTER TABLE exchange." + table + " SET TABLESPACE " + destination + ";")
        indexes = sql(
            "SELECT indexrelid::regclass::text FROM pg_index WHERE indrelid='exchange."
            + table
            + "'::regclass"
        ).splitlines()
        for index in indexes:
            if not re.fullmatch(r"exchange\.[a-z0-9_]+", index):
                raise ValueError("Unexpected index name")
            sql("ALTER INDEX " + index + " SET TABLESPACE " + destination + ";")
    print("Attached partitions moved to " + destination, flush=True)


def archive(month):
    os.umask(0o077)
    tables = month_tables(month)
    directory = RUNTIME / "archives" / month / uuid.uuid4().hex[:12]
    directory.mkdir(parents=True, mode=0o700)
    manifest = {
        "month": month,
        "row_hashes": {},
        "primary_keys": {},
        "files": {},
        "source": "local titan_demo",
        "mode": "attached-cold-tablespace",
    }
    with snapshot() as identifier:
        base = PRIMARY + [
            "pg_dump",
            "-U",
            "titan_demo",
            "-d",
            "titan_demo",
            "-Fc",
            "--no-owner",
            "--no-acl",
            "--no-tablespaces",
            "--snapshot=" + identifier,
        ]
        for name, args in [
            ("schema.dump", ["--schema-only", "--schema=exchange"]),
            (
                "data.dump",
                ["--data-only"]
                + [arg for table in tables for arg in ("-t", "exchange." + table)],
            ),
        ]:
            with (directory / name).open("wb") as output:
                result = subprocess.run(
                    base + args,
                    cwd=ROOT,
                    stdout=output,
                    stderr=subprocess.PIPE,
                    timeout=900,
                )
                if result.returncode:
                    raise RuntimeError("Archive dump failed: " + name)
            manifest["files"][name] = file_hash(directory / name)
        command = PRIMARY + [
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
        for table in tables:
            manifest["primary_keys"][table] = primary_key(table)
            manifest["row_hashes"][table] = row_hash(
                table, command, manifest["primary_keys"][table], identifier
            )
    (directory / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    verify(directory)
    move(month, "titan_history_cold")
    print("Verified monthly archive: " + str(directory), flush=True)
    return directory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("archive").add_argument("--month", required=True)
    sub.add_parser("warm").add_argument("--month", required=True)
    restore = sub.add_parser("restore")
    restore.add_argument("--directory", required=True)
    args = parser.parse_args()
    if args.command == "archive":
        archive(args.month)
    elif args.command == "warm":
        move(args.month, "pg_default")
    else:
        verify(args.directory, keep=True)


if __name__ == "__main__":
    main()
