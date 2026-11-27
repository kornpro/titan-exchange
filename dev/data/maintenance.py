#!/usr/bin/env python3
"""Bounded hourly maintenance. One old month per day is backed up, verified and moved; nothing is deleted."""
import argparse
import datetime as dt
import fcntl
import json
import signal
import subprocess
import threading
from control import ROOT, RUNTIME, run, sql, status, compose
from archive import archive

stopped = threading.Event()


def once():
    RUNTIME.mkdir(parents=True, exist_ok=True)
    with (RUNTIME / "maintenance.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        run(["bash", "dev/postgres/maintain.sh"], timeout=450)
        # Delivered queue rows are disposable. Immutable financial history remains available for rebuild.
        sql(
            "WITH batch AS (SELECT recorded_at,trade_id FROM exchange.history_deliveries WHERE delivered_at IS NOT NULL ORDER BY delivered_at LIMIT 10000) DELETE FROM exchange.history_deliveries d USING batch b WHERE d.recorded_at=b.recorded_at AND d.trade_id=b.trade_id;"
        )
        for node in ("shard0", "shard1"):
            sql("ANALYZE history.customer_trades;", node)
        # Refresh BRIN summaries in bounded batches. Autovacuum handles row cleanup.
        for node in ("shard0", "shard1"):
            indexes = sql(
                "SELECT indexrelid::regclass::text FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_am a ON a.oid=c.relam WHERE a.amname='brin' AND c.relkind='i' ORDER BY indexrelid LIMIT 120",
                node,
            )
            for index in indexes.splitlines():
                sql(
                    "SELECT brin_summarize_new_values('"
                    + index.replace("'", "''")
                    + "'::regclass);",
                    node,
                )
        today = dt.datetime.now(dt.timezone.utc).date().isoformat()
        dayfile = RUNTIME / "archive-day"
        if not dayfile.exists() or dayfile.read_text().strip() != today:
            # Keep the latest 12 months hot. All cold partitions remain attached and queryable.
            candidates = sql(
                """
                SELECT substring(c.relname from '[0-9]{4}_[0-9]{2}$') FROM pg_class c
                JOIN pg_inherits i ON i.inhrelid=c.oid
                WHERE i.inhparent='exchange.trades'::regclass AND c.reltablespace=0
                  AND c.relname ~ '^trades_[0-9]{4}_[0-9]{2}$'
                  AND to_date(right(c.relname,7),'YYYY_MM') < (date_trunc('month',now() AT TIME ZONE 'UTC')-interval '12 months')::date
                ORDER BY c.relname LIMIT 1
                """
            )
            if candidates:
                archive(candidates.replace("_", "-"))
            dayfile.write_text(today)
        report = status()
        report["checked_at"] = dt.datetime.now(dt.timezone.utc).isoformat()
        (RUNTIME / "maintenance-result.json").write_text(
            json.dumps(report, indent=2) + "\n"
        )
        print(
            "DATA_MAINTENANCE_COMPLETED pending=" + str(report["primary"]["pending"]),
            flush=True,
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--loop", action="store_true")
    args = parser.parse_args()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: stopped.set())
    while not stopped.is_set():
        if not (RUNTIME / "app.env").exists() or (
            args.loop and not (ROOT / "dev/runtime/environment.ready").exists()
        ):
            if not args.loop:
                raise RuntimeError("Run full environment first")
            stopped.wait(5)
            continue
        try:
            once()
        except (RuntimeError, subprocess.SubprocessError) as error:
            print("DATA_MAINTENANCE_FAILED type=" + type(error).__name__, flush=True)
            if not args.loop:
                raise
        if not args.loop:
            break
        stopped.wait(3600)


if __name__ == "__main__":
    main()
