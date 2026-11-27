#!/usr/bin/env python3
"""실제 이력 Mapper의 첫 페이지/깊은 페이지를 독립 PostgreSQL에서 측정합니다."""

import argparse
from decimal import Decimal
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
MAPPERS = {
    "orders": ("CustomerHistoryMapper.xml", "findOrders"),
    "trades": ("CustomerHistoryMapper.xml", "findTrades"),
    "audit": ("AdminAuditMapper.xml", "findByRoot"),
    "outbox": ("AdminOutboxMapper.xml", "failed"),
    "reconciliation": ("BalanceRunMapper.xml", "history"),
    "batches": ("BalanceBatchMapper.xml", "history"),
    "issues": ("BalanceBatchMapper.xml", "issues"),
}


def run(arguments, input_text=None):
    return subprocess.run(arguments, input=input_text, text=True, check=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout


def history_sql(resource, after, mapper_text):
    # SQL을 따로 복사하지 않습니다. 이 도구가 지원하지 않는 동적 태그가 생기면 중단합니다.
    select_id = MAPPERS[resource][1]
    mapper = ET.fromstring(mapper_text)
    select = mapper.find(f"select[@id='{select_id}']")
    pieces = [select.text or ""]
    for child in select:
        if child.tag == "include":
            fragment = mapper.find("sql[@id='" + child.attrib["refid"] + "']")
            if fragment is None or len(fragment):
                raise ValueError("검토가 필요한 SQL 조각입니다.")
            pieces.extend([fragment.text or "", child.tail or ""])
            continue
        if child.tag != "if" or len(child):
            raise ValueError("이력 Mapper의 새 동적 태그를 검토해주세요.")
        condition = child.attrib["test"]
        if condition in ("after != null", "afterTime != null", "afterAccount != null"):
            if after:
                pieces.append(child.text or "")
        elif condition in ("after == null", "afterTime == null"):
            if not after:
                pieces.append(child.text or "")
        elif condition not in ("market != null", "side != null", "status != null"):
            raise ValueError(f"지원하지 않는 조건: {condition}")
        pieces.append(child.tail or "")
    from_date = "2026-01-01" if resource == "orders" else "2026-01-15"
    to_date = "2026-02-01" if resource == "orders" else "2026-02-15"
    values = {
        "actorId": "'" + hashlib.md5(b"customer-0").hexdigest() + "'::uuid",
        "from": f"timestamptz '{from_date} 00:00:00+00'",
        "to": f"timestamptz '{to_date} 00:00:00+00'",
        "limit": "51",
        "rootUuid": "'" + hashlib.md5(b"root-0").hexdigest() + "'::uuid",
        "accountId": "'" + hashlib.md5(b"account-0").hexdigest() + "'::uuid",
        "asset": "'QUOTE'",
        "batchId": "'" + hashlib.md5(b"batch-0").hexdigest() + "'::uuid",
    }
    if after:
        # 커서 값은 이 임시 DB에서 읽습니다. 불일치 목록만 UUID+자산을 사용합니다.
        values["after.id"] = "'" + str(uuid.UUID(after["id"])) + "'::uuid"
        if resource == "issues":
            values["afterAccount"] = values["after.id"]
            values["afterAsset"] = "'" + after["time"].replace("'", "''") + "'"
        else:
            values["after.time"] = "timestamptz '" + after["time"].replace("'", "''") + "'"
            values["afterTime"] = values["after.time"]
            values["afterId"] = values["after.id"]
    return re.sub(r"#\{([^},]+)[^}]*\}", lambda match: values[match[1]], "".join(pieces))


def scanned_relations(plan):
    names = set()
    if plan.get("Actual Loops", 0) > 0 and "Relation Name" in plan:
        names.add(plan["Relation Name"])
    for child in plan.get("Plans", []):
        names.update(scanned_relations(child))
    return names


def has_sort(plan):
    if plan["Node Type"] in ("Sort", "Incremental Sort"):
        return True
    return any(has_sort(child) for child in plan.get("Plans", []))


def measure(sql, query, samples, reference, depth, resource):
    columns = "id::text,side" if resource == "trades" else "id::text"
    if resource == "issues":
        columns = "id::text,time"
    expected_lines = sql(f"""
        SELECT {columns} FROM ({reference}) expected OFFSET {depth} LIMIT 51;
    """).splitlines()
    actual_lines = sql(query).splitlines()
    expected = [line.split("|", 1)[0] for line in expected_lines]
    id_column = 1 if resource == "audit" else 0
    actual = [line.split("|")[id_column] for line in actual_lines]
    if resource == "issues":
        # 불일치 목록의 한 행은 계정 UUID와 자산의 조합으로 구분합니다.
        expected = expected_lines
        actual = ["|".join(line.split("|")[1:3]) for line in actual_lines]
        batch_id = str(uuid.UUID(hashlib.md5(b"batch-0").hexdigest()))
        if any(line.split("|")[0] != batch_id for line in actual_lines):
            raise ValueError("다른 점검 회차의 불일치가 섞였습니다.")
        for line in actual_lines:
            fields = line.split("|")
            if fields[2] == "BASE":
                if fields[3] != "MISMATCH" or fields[5:11] != ["1", "1000", "999", "100", "100", ""]:
                    raise ValueError("불일치의 비교 금액이 다릅니다.")
            elif fields[2] == "QUOTE":
                if fields[3] != "ERROR" or fields[5:11] != ["", "", "", "", "", "TEST_ONLY"]:
                    raise ValueError("오류의 코드 또는 NULL 금액이 다릅니다.")
            else:
                raise ValueError("예상하지 않은 자산입니다.")
    if len(expected) != 51 or actual != expected:
        raise ValueError("페이지의 ID와 정렬 순서가 기대 결과와 다릅니다.")
    if resource == "batches":
        for line in actual_lines:
            fields = line.split("|")
            if fields[1] != "COMPLETED" or fields[8:11] != ["100", "1", "0"]:
                raise ValueError("점검 회차의 상태 또는 집계 건수가 다릅니다.")
    if resource == "trades":
        for expected_line, actual_line in zip(expected_lines, actual_lines):
            side = expected_line.split("|")[1]
            fields = actual_line.split("|")
            order = "order-4" if side == "BUY" else "order-2"
            order_id = str(uuid.UUID(hashlib.md5(order.encode()).hexdigest()))
            fee = Decimal("0.01") if side == "BUY" else Decimal("1")
            amounts = [Decimal(value) for value in fields[4:7]]
            if (fields[1:4] != [order_id, "BASE-QUOTE", side]
                    or amounts != [Decimal("100"), Decimal("1"), Decimal("100")]
                    or Decimal(fields[7]) != fee):
                raise ValueError("체결의 고객 주문·매수/매도·수수료가 기대 결과와 다릅니다.")
    if resource == "reconciliation":
        account_id = str(uuid.UUID(hashlib.md5(b"account-0").hexdigest()))
        for line in actual_lines:
            fields = line.split("|")
            entry_count = int(fields[7])
            actual_available = Decimal("999") if entry_count % 10 == 0 else Decimal("1000")
            amounts = [Decimal(value) for value in fields[8:12]]
            if (fields[3:5] != [account_id, "QUOTE"]
                    or amounts != [Decimal("1000"), actual_available, Decimal("100"), Decimal("100")]):
                raise ValueError("대사 이력의 계정·자산·비교 금액이 기대 결과와 다릅니다.")
    # 첫 1회는 워밍업입니다. 콜드 캐시나 HTTP 응답 시간으로 해석하면 안 됩니다.
    sql(query)
    plans = []
    for _ in range(samples):
        plan = json.loads(sql("EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query))[0]
        if plan["Plan"]["Actual Rows"] != 51:
            raise ValueError("51건 페이지를 얻지 못했습니다. 데이터와 Mapper를 확인해주세요.")
        if resource in ("reconciliation", "batches", "issues") and has_sort(plan["Plan"]):
            raise ValueError("대사 이력에서 추가 정렬이 발생했습니다. UUID 컬럼 정렬과 인덱스를 확인해주세요.")
        relations = scanned_relations(plan["Plan"])
        if resource in ("trades", "audit") and any(name.endswith(("202512", "202603")) for name in relations):
            raise ValueError("검색 기간 밖의 파티션을 읽었습니다.")
        plans.append(plan)
    elapsed = [plan["Execution Time"] for plan in plans]
    return {"sql": query, "median_ms": statistics.median(elapsed),
            "min_ms": min(elapsed), "max_ms": max(elapsed),
            "scanned_relations": sorted(scanned_relations(plans[0]["Plan"])), "plans": plans}


def main(resource):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rows", type=int, default=100000)
    parser.add_argument("--samples", type=int, default=5)
    parser.add_argument("--same-time", action="store_true",
                        help="실패 알림 또는 대사 이력의 저장 시각을 같게 만들어 동시각 집중을 검증합니다.")
    parser.add_argument("--tuned", action="store_true", help="동일2GiB 자원에서 로컬 DB 튜닝 설정 적용")
    args = parser.parse_args()
    if not 10000 <= args.rows <= 1000000:
        parser.error("rows는 10000~1000000입니다.")
    if not 3 <= args.samples <= 20:
        parser.error("samples는 3~20입니다.")
    if args.same_time and resource not in ("outbox", "reconciliation", "batches"):
        parser.error("same-time은 outbox, reconciliation, batches 측정에만 사용합니다.")
    docker = shutil.which("docker")
    if not docker:
        parser.error("실행 중인 Docker가 필요합니다.")
    signal.signal(signal.SIGTERM, lambda number, frame: sys.exit(128 + number))
    name = f"titan-{resource}-benchmark-" + uuid.uuid4().hex
    output = ROOT / "dev/runtime/performance" / name
    output.mkdir(parents=True)
    mapper_path = ROOT / "src/main/resources/mappers" / MAPPERS[resource][0]
    mapper_text = mapper_path.read_text()

    def sql(statement):
        return run([docker, "exec", "-i", name, "psql", "-X", "-qAt",
                    "-v", "ON_ERROR_STOP=1", "-U", "benchmark", "-d", "titan_benchmark"],
                   "SET statement_timeout='5min';\n" + statement)

    try:
        print(f"임시 DB 생성: {name}", flush=True)
        # 외부 DB 주소를 받지 않고 포트·네트워크·영구 볼륨을 연결하지 않습니다.
        run([docker, "run", "-d", "--name", name, "--network", "none", "--memory", "2g", "--shm-size", "256m",
             "--cpus", "2", "-e", "POSTGRES_USER=benchmark", "-e", "POSTGRES_DB=titan_benchmark",
             "-e", "POSTGRES_HOST_AUTH_METHOD=trust", IMAGE] +
            (["postgres"] + [argument for line in (ROOT / "dev/postgres/settings.conf").read_text().splitlines()
                            if line and not line.startswith("#") for argument in ("-c", line)]
             if args.tuned else []))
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
        print(f"합성 {resource} {args.rows:,}건과 참조 데이터 생성", flush=True)
        base_seed = Path(__file__).with_name("seed-orders.sql").read_text()
        if resource == "trades":
            sql(base_seed.replace(":rows", "10000"))
        seed = Path(__file__).with_name(f"seed-{resource}.sql").read_text()
        seed_sql = seed.replace(":rows", str(args.rows))
        seed_sql = seed_sql.replace(":same_time", "TRUE" if args.same_time else "FALSE")
        sql(seed_sql)

        # OFFSET은 커서 준비와 정답 대조에만 씁니다. 측정 SQL에는 없습니다.
        if resource in ("orders", "audit", "reconciliation"):
            target_rows = args.rows // 2
        elif resource == "outbox":
            target_rows = args.rows // 10
        else:
            target_rows = args.rows
        depth = int(target_rows * 0.9)
        if resource == "orders":
            reference = """
                SELECT created_at AS time,id FROM exchange.orders
                WHERE account_id=md5('account-0')::uuid
                ORDER BY created_at DESC,id DESC
            """
        elif resource == "trades":
            reference = """
                SELECT recorded_at AS time,trade_id AS id,side FROM exchange.account_trades
                WHERE account_id=md5('account-0')::uuid
                ORDER BY recorded_at DESC,trade_id DESC
            """
        elif resource == "audit":
            reference = """
                SELECT occurred_at AS time,id FROM exchange.admin_audit_logs
                WHERE root_uuid=md5('root-0')::uuid ORDER BY occurred_at,id
            """
        elif resource == "reconciliation":
            reference = """
                SELECT recorded_at AS time,id FROM exchange.balance_reconciliation_runs
                WHERE account_id=md5('account-0')::uuid AND asset_code='QUOTE'
                  AND recorded_at >= timestamptz '2026-01-15 00:00:00+00'
                  AND recorded_at < timestamptz '2026-02-15 00:00:00+00'
                ORDER BY recorded_at,id
            """
        elif resource == "batches":
            reference = """
                SELECT started_at AS time,id FROM exchange.balance_check_batches
                WHERE started_at >= timestamptz '2026-01-15 00:00:00+00'
                  AND started_at < timestamptz '2026-02-15 00:00:00+00'
                ORDER BY started_at,id
            """
        elif resource == "issues":
            reference = """
                SELECT asset_code AS time,account_id AS id FROM exchange.balance_check_issues
                WHERE batch_id=md5('batch-0')::uuid ORDER BY account_id,asset_code
            """
        else:
            reference = """
                SELECT created_at AS time,id FROM exchange.outbox
                WHERE status='FAILED' ORDER BY created_at,id
            """
        if resource in ("batches", "issues"):
            target_rows = int(sql(f"SELECT count(*) FROM ({reference}) expected;"))
            depth = int(target_rows * 0.9)
        after = json.loads(sql(f"""
            SELECT json_build_object('time',time,'id',id)
            FROM ({reference}) expected OFFSET {depth - 1} LIMIT 1;
        """))
        results = {}
        cases = [("first_page", None, 0), ("after_90_percent", after, depth)]
        if resource in ("batches", "issues"):
            # 50번째 다음과 같은 계정의 첫 자산 다음을 각각 확인합니다.
            for label, position in (("second_page", 50), ("after_first_row", 1)):
                cursor = json.loads(sql(f"""
                    SELECT json_build_object('time',time,'id',id)
                    FROM ({reference}) expected OFFSET {position - 1} LIMIT 1;
                """))
                cases.append((label, cursor, position))
        for label, cursor, position in cases:
            print(f"측정: {label}", flush=True)
            results[label] = measure(
                sql, history_sql(resource, cursor, mapper_text), args.samples,
                reference, position, resource)
        table = {"orders": "orders", "trades": "trades",
                 "audit": "admin_audit_logs", "outbox": "outbox",
                 "reconciliation": "balance_reconciliation_runs",
                 "batches": "balance_check_batches", "issues": "balance_check_issues"}[resource]
        if resource in ("orders", "outbox", "reconciliation", "batches", "issues"):
            table_bytes = int(sql(f"SELECT pg_total_relation_size('exchange.{table}');"))
        else:
            table_bytes = int(sql(f"""
                SELECT sum(pg_total_relation_size(relid))
                FROM pg_partition_tree('exchange.{table}') WHERE isleaf;
            """))
        report = {
            "image": IMAGE, "postgres": sql("SELECT version();").strip(),
            "docker": json.loads(run([docker, "info", "--format", "{{json .}}"])),
            "container_limits": {"memory_bytes": 2147483648, "cpus": 2},
            "tuned": args.tuned, "resource": resource, "rows": args.rows, "target_account_rows": target_rows,
            "same_time": args.same_time,
            "cursor_depth": depth, "samples": args.samples, "warmup": 1,
            "mapper_sha256": hashlib.sha256(mapper_text.encode()).hexdigest(),
            "migrations": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                           for path in migrations},
            "seed_sha256": hashlib.sha256(seed.encode()).hexdigest(),
            "base_seed_sha256": hashlib.sha256(base_seed.encode()).hexdigest(),
            "source_commit": run(["git", "-C", str(ROOT), "rev-parse", "HEAD"]).strip(),
            "working_tree_changes": run(["git", "-C", str(ROOT), "status", "--short"]),
            "table_bytes": table_bytes,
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


def execute(resource):
    try:
        main(resource)
    except subprocess.CalledProcessError as error:
        print(error.stderr, file=sys.stderr)
        sys.exit(error.returncode)
