#!/usr/bin/env python3
"""입출금 점검 회차·결과·조치 메모의 실제 Mapper SQL을 격리 DB에서 측정합니다."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import signal
import statistics
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET

from history import ROOT, IMAGE, run, has_sort


def quoted(value):
    return "'" + str(value).replace("'", "''") + "'"


def fixture_id(value):
    return str(uuid.UUID(hashlib.md5(value.encode()).hexdigest()))


def mapper_sql(text, select_id, values, after, issues_only):
    mapper = ET.fromstring(text)
    select = mapper.find(f"select[@id='{select_id}']")
    if select is None:
        raise ValueError("Mapper 조회를 찾지 못했습니다.")
    pieces = [select.text or ""]
    for child in select:
        if child.tag == "include":
            fragment = mapper.find("sql[@id='" + child.attrib["refid"] + "']")
            if fragment is None or len(fragment):
                raise ValueError("새 SQL 조각을 검토하세요.")
            pieces.append(fragment.text or "")
        elif child.tag == "if" and not len(child):
            condition = child.attrib["test"]
            if condition not in ("afterTime != null", "issuesOnly"):
                raise ValueError(f"지원하지 않는 조건: {condition}")
            if (condition == "afterTime != null" and after) or (condition == "issuesOnly" and issues_only):
                pieces.append(child.text or "")
        else:
            raise ValueError("새 Mapper 태그를 검토하세요.")
        pieces.append(child.tail or "")
    return re.sub(r"#\{([^},]+)[^}]*\}", lambda match: values[match[1]], "".join(pieces))


def nodes(plan):
    yield plan
    for child in plan.get("Plans", []):
        yield from nodes(child)


def measure(sql, query, expected, samples):
    # 전체 반환 값을 비교합니다. JSON 보고서·NULL·메모 개행도 검사합니다.
    actual = json.loads(sql(f"SELECT COALESCE(json_agg(t),'[]') FROM ({query}) t;"))
    if actual != expected:
        raise ValueError("실제 Mapper의 반환 값·순서가 기준 조회와 다릅니다.")
    sql(query)  # 워밍업. HTTP나 콜드 캐시 측정이 아닙니다.
    plans = []
    for _ in range(samples):
        plan = json.loads(sql("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query))[0]
        if plan["Plan"]["Actual Rows"] != len(expected):
            raise ValueError("실행 계획의 반환 건수가 다릅니다.")
        if has_sort(plan["Plan"]):
            raise ValueError("추가 정렬이 발생했습니다. UUID 컬럼과 인덱스를 확인하세요.")
        for node in nodes(plan["Plan"]):
            if node.get("Actual Loops", 0) and node["Node Type"] == "Seq Scan":
                raise ValueError("전체 테이블 순회가 발생했습니다.")
            if node.get("Rows Removed by Filter", 0) * node.get("Actual Loops", 0) > 1000:
                raise ValueError("커서 앞의 행을 과도하게 읽어 버리고 있습니다.")
        plans.append(plan)
    elapsed = [plan["Execution Time"] for plan in plans]
    return {"sql": query, "rows": len(expected), "median_ms": statistics.median(elapsed),
            "min_ms": min(elapsed), "max_ms": max(elapsed), "plans": plans}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rows", type=int, default=100000)
    parser.add_argument("--samples", type=int, default=5)
    parser.add_argument("--same-time", action="store_true")
    args = parser.parse_args()
    if not 10000 <= args.rows <= 1000000 or not 3 <= args.samples <= 20:
        parser.error("rows는 10000~1000000, samples는 3~20입니다.")
    docker = shutil.which("docker")
    if not docker:
        parser.error("실행 중인 Docker가 필요합니다.")
    signal.signal(signal.SIGTERM, lambda number, frame: sys.exit(128 + number))
    name = "titan-transfer-history-" + uuid.uuid4().hex
    output = ROOT / "dev/runtime/performance" / name
    output.mkdir(parents=True)
    paths = [ROOT / "src/main/resources/mappers" / file for file in
             ("TransferBatchMapper.xml", "TransferResultNoteMapper.xml")]
    texts = [path.read_text() for path in paths]
    migrations = sorted((ROOT / "src/main/resources/db/migration").glob("V*.sql"),
                        key=lambda path: int(path.name.split("__")[0][1:]))
    seed = Path(__file__).with_name("seed-transfer-history.sql").read_text()

    def sql(statement):
        return run([docker, "exec", "-i", name, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
                    "-U", "benchmark", "-d", "titan_benchmark"],
                   "SET timezone='UTC'; SET statement_timeout='5min';\n" + statement)

    try:
        print(f"임시 DB: {name}", flush=True)
        run([docker, "run", "-d", "--name", name, "--network", "none", "--memory", "1g", "--cpus", "2",
             "-e", "POSTGRES_USER=benchmark", "-e", "POSTGRES_DB=titan_benchmark",
             "-e", "POSTGRES_HOST_AUTH_METHOD=trust", IMAGE])
        for _ in range(60):
            try:
                run([docker, "exec", name, "pg_isready", "-h", "127.0.0.1", "-U", "benchmark", "-d", "titan_benchmark"])
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise RuntimeError("임시 DB 준비 시간이 초과되었습니다.")
        sql("\n".join(path.read_text() for path in migrations))
        print(f"회차·결과·메모 각각 {args.rows:,}건 생성", flush=True)
        sql(seed.replace(":rows", str(args.rows)).replace(":same_time", "TRUE" if args.same_time else "FALSE"))
        batch = quoted(fixture_id("batch-2")) + "::uuid"
        transfer = quoted(fixture_id("transfer-2")) + "::uuid"
        period = "created_at >= timestamptz '2026-01-15' AND created_at < timestamptz '2026-02-15'"
        cases = {
            "batches": (0, "history", f"SELECT * FROM exchange.transfer_check_batches WHERE {period} ORDER BY created_at,id", "created_at", "id"),
            "results": (0, "results", f"SELECT batch_id,transfer_id,target_created_at,outcome,checked_at,report::text,error_code,uuid FROM exchange.transfer_check_results WHERE batch_id={batch} ORDER BY target_created_at,transfer_id", "target_created_at", "transfer_id"),
            "issues": (0, "results", f"SELECT batch_id,transfer_id,target_created_at,outcome,checked_at,report::text,error_code,uuid FROM exchange.transfer_check_results WHERE batch_id={batch} AND outcome<>'MATCH' ORDER BY target_created_at,transfer_id", "target_created_at", "transfer_id"),
            "notes": (1, "history", f"SELECT * FROM exchange.transfer_result_notes WHERE batch_id={batch} AND transfer_id={transfer} ORDER BY id", None, "id"),
        }
        results = {}
        for resource, (index, select, reference, time_column, id_column) in cases.items():
            count = int(sql(f"SELECT count(*) FROM ({reference}) t;"))
            results[resource] = {"target_rows": count, "pages": {}}
            for label, depth in (("first", 0), ("second", 50), ("after_first", 1), ("deep_90_percent", int(count * .9)), ("tail", count - 3)):
                values = {"from": "timestamptz '2026-01-15'", "to": "timestamptz '2026-02-15'",
                          "batchId": batch, "transferId": transfer, "afterId": "0"}
                if depth:
                    cursor = json.loads(sql(f"SELECT row_to_json(t) FROM ({reference} OFFSET {depth-1} LIMIT 1) t;"))
                    values["afterId"] = str(int(cursor[id_column])) if resource == "notes" else quoted(uuid.UUID(cursor[id_column])) + "::uuid"
                    if time_column:
                        values["afterTime"] = "timestamptz " + quoted(cursor[time_column])
                expected = json.loads(sql(f"SELECT json_agg(t) FROM ({reference} OFFSET {depth} LIMIT 51) t;"))
                query = mapper_sql(texts[index], select, values, depth > 0, resource == "issues")
                print(f"측정: {resource}/{label}", flush=True)
                results[resource]["pages"][label] = measure(sql, query, expected, args.samples)
        report = {
            "image": IMAGE, "postgres": sql("SELECT version();").strip(),
            "container_limits": {"memory_bytes": 1073741824, "cpus": 2},
            "rows_per_table": args.rows, "same_time": args.same_time, "samples": args.samples, "warmup": 1,
            "mapper_sha256": {path.name: hashlib.sha256(text.encode()).hexdigest() for path, text in zip(paths, texts)},
            "migrations": {path.name: hashlib.sha256(path.read_bytes()).hexdigest() for path in migrations},
            "seed_sha256": hashlib.sha256(seed.encode()).hexdigest(),
            "script_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            "source_commit": run(["git", "-C", str(ROOT), "rev-parse", "HEAD"]).strip(),
            "working_tree_changes": run(["git", "-C", str(ROOT), "status", "--short"]),
            "table_bytes": {table: int(sql(f"SELECT pg_total_relation_size('exchange.{table}');")) for table in
                            ("transfer_check_batches", "transfer_check_results", "transfer_result_notes")},
            "results": results,
        }
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        for resource, result in results.items():
            print(resource, {key: round(page["median_ms"], 3) for key, page in result["pages"].items()})
        print(f"결과: {output / 'report.json'}", flush=True)
    finally:
        cleanup = subprocess.run([docker, "rm", "-f", "-v", name], capture_output=True, text=True)
        if cleanup.returncode:
            print(f"정리 확인 필요: {name}\n{cleanup.stderr}", file=sys.stderr)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        print(error.stderr, file=sys.stderr)
        sys.exit(error.returncode)
