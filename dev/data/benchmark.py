#!/usr/bin/env python3
"""Measure BRIN/GIN on one million ordered history rows in an isolated PostgreSQL."""
import json
from pathlib import Path
import statistics
import time
import uuid
from control import ROOT, run


def main():
    token = uuid.uuid4().hex[:10]
    name = "titan-data-bench-" + token
    folder = ROOT / "dev/runtime/data-benchmark" / token
    folder.mkdir(parents=True)
    created = False

    def sql(statement):
        return run(
            [
                "docker",
                "exec",
                "-i",
                name,
                "psql",
                "-XqAt",
                "-U",
                "bench",
                "-d",
                "bench",
                "-v",
                "ON_ERROR_STOP=1",
            ],
            statement=statement,
            timeout=600,
        )

    queries = {
        "time_range": "SELECT count(*) FROM history WHERE recorded_at >= '2026-01-06 18:53:20+00' AND recorded_at < '2026-01-06 18:55:00+00'",
        "json_filter": 'SELECT count(*) FROM history WHERE body @> \'{"market":"RARE-KRW"}\'::jsonb',
    }
    try:
        run(
            [
                "docker",
                "create",
                "--name",
                name,
                "--label",
                "titan.data.bench=" + token,
                "--memory",
                "768m",
                "-e",
                "POSTGRES_USER=bench",
                "-e",
                "POSTGRES_DB=bench",
                "-e",
                "POSTGRES_PASSWORD=isolated-only",
                "postgres:18.1",
                "-c",
                "shared_buffers=128MB",
            ]
        )
        created = True
        run(["docker", "start", name])
        for _ in range(60):
            try:
                run(["docker", "exec", name, "pg_isready", "-U", "bench"])
                break
            except RuntimeError:
                time.sleep(1)
        sql(
            """
          SET timezone='UTC'; CREATE TABLE history(id bigint PRIMARY KEY,recorded_at timestamptz NOT NULL,body jsonb NOT NULL);
          INSERT INTO history SELECT n,'2026-01-01'::timestamptz+n*interval '1 second',
            jsonb_build_object('market',CASE WHEN n%1000=0 THEN 'RARE-KRW' ELSE 'BTC-KRW' END,'side','BUY','payload',repeat('x',100))
          FROM generate_series(1,1000000)n;
          ANALYZE history;
          """
        )
        report = {
            "rows": 1000000,
            "samples": {},
            "counts": {},
            "note": "Same local DB and data; warm-cache medians. No planner forcing.",
        }
        for phase in ("before", "after"):
            if phase == "after":
                sql(
                    "CREATE INDEX history_brin ON history USING brin(recorded_at) WITH(pages_per_range=64,autosummarize=on); CREATE INDEX history_gin ON history USING gin(body jsonb_path_ops); ANALYZE history;"
                )
            report["samples"][phase] = {}
            for key, query in queries.items():
                count = int(sql(query))
                previous = report["counts"].setdefault(key, count)
                if previous != count:
                    raise RuntimeError("Index changed query results")
                plans = [
                    json.loads(sql("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) " + query))[0]
                    for _ in range(6)
                ]
                report["samples"][phase][key] = {
                    "median_ms": statistics.median(
                        p["Execution Time"] for p in plans[1:]
                    ),
                    "plans": plans,
                }
        report["index_bytes"] = json.loads(
            sql(
                "SELECT json_object_agg(indexrelname,pg_relation_size(indexrelid)) FROM pg_stat_user_indexes"
            )
        )
        (folder / "result.json").write_text(json.dumps(report, indent=2) + "\n")
        print(
            json.dumps(
                {
                    phase: {q: v["median_ms"] for q, v in values.items()}
                    for phase, values in report["samples"].items()
                },
                indent=2,
            )
        )
        print("Result: " + str(folder / "result.json"))
    finally:
        if created:
            if (
                run(
                    [
                        "docker",
                        "inspect",
                        "--format",
                        '{{index .Config.Labels "titan.data.bench"}}',
                        name,
                    ]
                )
                != token
            ):
                raise RuntimeError("Ownership mismatch")
            run(["docker", "rm", "-f", "-v", name])


if __name__ == "__main__":
    main()
