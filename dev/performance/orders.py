#!/usr/bin/env python3
"""실제 주문 Mapper의 첫 페이지/깊은 페이지를 독립 PostgreSQL에서 측정합니다."""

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

ROOT = Path(__file__).resolve().parents[2]
IMAGE = "postgres:18.1"
MAPPER = ROOT / "src/main/resources/mappers/CustomerHistoryMapper.xml"


def run(arguments, input_text=None):
    return subprocess.run(arguments, input=input_text, text=True, check=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout


def order_sql(after):
    # SQL을 따로 복사하지 않습니다. 이 도구가 지원하지 않는 동적 태그가 생기면 중단합니다.
    select = ET.parse(MAPPER).getroot().find("select[@id='findOrders']")
    pieces = [select.text or ""]
    for child in select:
        if child.tag != "if" or len(child):
            raise ValueError("주문 Mapper의 새 동적 태그를 검토해주세요.")
        condition = child.attrib["test"]
        if condition == "after != null":
            if after:
                pieces.append(child.text or "")
        elif condition == "after == null":
            if not after:
                pieces.append(child.text or "")
        elif condition not in ("market != null", "side != null", "status != null"):
            raise ValueError(f"지원하지 않는 조건: {condition}")
        pieces.append(child.tail or "")
    values = {
        "actorId": "'" + hashlib.md5(b"customer-0").hexdigest() + "'::uuid",
        "from": "timestamptz '2026-01-01 00:00:00+00'",
        "to": "timestamptz '2026-02-01 00:00:00+00'",
        "limit": "51",
    }
    if after:
        # 커서는 이 임시 DB에서 읽은 시각과 UUID뿐입니다.
        values["after.time"] = "timestamptz '" + after["time"].replace("'", "''") + "'"
        values["after.id"] = "'" + str(uuid.UUID(after["id"])) + "'::uuid"
    return re.sub(r"#\{([^},]+)[^}]*\}", lambda match: values[match[1]], "".join(pieces))


def measure(sql, query, samples, depth):
    expected = sql(f"""
        SELECT id::text FROM exchange.orders WHERE account_id=md5('account-0')::uuid
        ORDER BY created_at DESC,id DESC OFFSET {depth} LIMIT 51;
    """).splitlines()
    actual = [line.split("|", 1)[0] for line in sql(query).splitlines()]
    if len(expected) != 51 or actual != expected:
        raise ValueError("페이지의 주문 ID와 정렬 순서가 기대 결과와 다릅니다.")
    # 첫 1회는 워밍업입니다. 콜드 캐시나 HTTP 응답 시간으로 해석하면 안 됩니다.
    sql(query)
    plans = []
    for _ in range(samples):
        plan = json.loads(sql("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query))[0]
        if plan["Plan"]["Actual Rows"] != 51:
            raise ValueError("51건 페이지를 얻지 못했습니다. 데이터와 Mapper를 확인해주세요.")
        plans.append(plan)
    elapsed = [plan["Execution Time"] for plan in plans]
    return {"sql": query, "median_ms": statistics.median(elapsed),
            "min_ms": min(elapsed), "max_ms": max(elapsed), "plans": plans}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rows", type=int, default=100000)
    parser.add_argument("--samples", type=int, default=5)
    args = parser.parse_args()
    if not 10000 <= args.rows <= 1000000:
        parser.error("rows는 10000~1000000입니다.")
    if not 3 <= args.samples <= 20:
        parser.error("samples는 3~20입니다.")
    docker = shutil.which("docker")
    if not docker:
        parser.error("실행 중인 Docker가 필요합니다.")
    signal.signal(signal.SIGTERM, lambda number, frame: sys.exit(128 + number))
    name = "titan-orders-benchmark-" + uuid.uuid4().hex
    output = ROOT / "dev/runtime/performance" / name
    output.mkdir(parents=True)

    def sql(statement):
        return run([docker, "exec", "-i", name, "psql", "-X", "-qAt",
                    "-v", "ON_ERROR_STOP=1", "-U", "benchmark", "-d", "titan_benchmark"],
                   "SET statement_timeout='5min';\n" + statement)

    try:
        print(f"임시 DB 생성: {name}", flush=True)
        # 외부 DB 주소를 받지 않고 포트·네트워크·영구 볼륨을 연결하지 않습니다.
        run([docker, "run", "-d", "--name", name, "--network", "none", "--memory", "1g",
             "--cpus", "2", "-e", "POSTGRES_USER=benchmark", "-e", "POSTGRES_DB=titan_benchmark",
             "-e", "POSTGRES_HOST_AUTH_METHOD=trust", IMAGE])
        for attempt in range(60):
            try:
                # 초기화 중의 임시 Unix 소켓 서버가 아닌 최종 서버를 기다립니다.
                run([docker, "exec", name, "pg_isready", "-h", "127.0.0.1",
                     "-U", "benchmark", "-d", "titan_benchmark"])
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else:
            raise RuntimeError("임시 PostgreSQL 준비 시간이 초과되었습니다.")
        migrations = sorted((ROOT / "src/main/resources/db/migration").glob("V*.sql"),
                            key=lambda path: int(path.name.split("__")[0][1:]))
        sql("\n".join(path.read_text() for path in migrations))
        print(f"합성 주문 {args.rows:,}건과 참조 데이터 생성", flush=True)
        seed = Path(__file__).with_name("seed-orders.sql").read_text()
        sql(seed.replace(":rows", str(args.rows)))

        # OFFSET은 커서 준비와 정답 대조에만 씁니다. 측정 SQL에는 없습니다.
        depth = int((args.rows // 2) * 0.9)
        after = json.loads(sql(f"""
            SELECT json_build_object('time',created_at,'id',id)
            FROM exchange.orders WHERE account_id=md5('account-0')::uuid
            ORDER BY created_at DESC,id DESC OFFSET {depth - 1} LIMIT 1;
        """))
        results = {}
        for label, cursor in (("first_page", None), ("after_90_percent", after)):
            print(f"측정: {label}", flush=True)
            results[label] = measure(sql, order_sql(cursor), args.samples, depth if cursor else 0)
        report = {
            "image": IMAGE, "postgres": sql("SELECT version();").strip(),
            "docker": json.loads(run([docker, "info", "--format", "{{json .}}"])),
            "container_limits": {"memory_bytes": 1073741824, "cpus": 2},
            "orders": args.rows, "target_account_orders": args.rows // 2,
            "cursor_depth": depth, "samples": args.samples, "warmup": 1,
            "mapper_sha256": hashlib.sha256(MAPPER.read_bytes()).hexdigest(),
            "migrations": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                           for path in migrations},
            "seed_sha256": hashlib.sha256(seed.encode()).hexdigest(),
            "source_commit": run(["git", "-C", str(ROOT), "rev-parse", "HEAD"]).strip(),
            "working_tree_changes": run(["git", "-C", str(ROOT), "status", "--short"]),
            "order_table_bytes": int(sql("SELECT pg_total_relation_size('exchange.orders');")),
            "results": results,
        }
        # Docker 전체 설정에는 호스트 정보가 포함될 수 있으므로 성능 환경 정보만 남깁니다.
        report["docker"] = {key: report["docker"].get(key)
                            for key in ("ServerVersion", "Architecture", "NCPU", "MemTotal")}
        (output / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
        for label, result in results.items():
            print(f"{label}: 중앙값 {result['median_ms']:.3f} ms")
        print(f"결과: {output / 'report.json'}")
    finally:
        # 이번 실행의 무작위 이름만 삭제합니다. 기존 개발 DB/컨테이너에는 접근하지 않습니다.
        cleanup = subprocess.run([docker, "rm", "-f", "-v", name], capture_output=True, text=True)
        if cleanup.returncode:
            print(f"임시 컨테이너 정리 확인 필요: {name}\n{cleanup.stderr}")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as error:
        print(error.stderr, file=sys.stderr)
        sys.exit(error.returncode)
