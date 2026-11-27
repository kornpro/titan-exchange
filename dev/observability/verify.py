"""실제 앱 로그와 검색 결과를 대조하고 새 요청 로그의 수집을 확인합니다."""
from collections import defaultdict
import json
from pathlib import Path
import ssl
import time
from urllib.parse import quote
from urllib.request import urlopen
from setup import call, SEARCH, KIBANA

RUNTIME = Path(__file__).resolve().parents[1] / "runtime"


def documents(root):
    result = call(SEARCH + "/titan-logs-*/_search", {
        "size": 1000, "track_total_hits": True, "query": {"term": {"root_uuid": root}},
        "sort": [{"uuid": "asc"}, {"sequence": "asc"}]})
    if result["hits"]["total"]["value"] >= 1000:
        raise AssertionError("검증 범위가 너무 큽니다. 이 검증은 짧은 실습 흐름용입니다.")
    return [row["_source"] for row in result["hits"]["hits"]]


def wait_documents(root, count):
    for _ in range(90):
        rows = documents(root)
        if len(rows) >= count:
            return rows
        time.sleep(1)
    raise AssertionError("로그 수집 대기 시간 초과: " + root)


def signature(row):
    return row["uuid"], int(row["sequence"]), row["message"]


def source_documents(root, runtime=RUNTIME):
    """앱 ECS 로그와 분석 작업자의 MDC 로그를 같은 실행 필드로 읽습니다."""
    rows = []
    paths = [runtime / "app.log", *sorted((runtime / "analytics-logs").glob("*.json"))]
    for path in paths:
        with path.open() as lines:
            for line in lines:
                try:
                    row = json.loads(line)
                except ValueError:
                    continue  # Spring 시작 배너 등 JSON이 아닌 줄
                if not isinstance(row, dict):
                    continue
                trace = row.get("mdc") if path.name != "app.log" else row
                if not isinstance(trace, dict):
                    continue
                if trace.get("root_uuid") == root and "sequence" in trace:
                    rows.append({**trace, "message": row["message"]})
    return rows


def assert_same_logs(source, indexed):
    # 집합으로 비교하면 중복을 놓칩니다. 건수까지 유지한 목록을 대조합니다.
    assert sorted(map(signature, indexed)) == sorted(map(signature, source)), "원본과 색인 로그 불일치"


def wait_matching_documents(root, attempts=90):
    # 분석 작업자가 뒤늦게 원본을 추가할 수 있어 최초 건수만 기다리지 않습니다.
    previous = None
    stable = 0
    for _ in range(attempts):
        source = source_documents(root)
        indexed = documents(root)
        current = sorted(map(signature, source))
        if current and current == sorted(map(signature, indexed)):
            stable = stable + 1 if current == previous else 0
            previous = current
            if stable >= 2:
                return source, indexed
        else:
            previous = None
            stable = 0
        time.sleep(1)
    raise AssertionError("원본/색인 일치 대기 시간 초과: " + root)


def discover_link(query, grouped):
    # 저장된 뷰를 덮어쓰지 않고, 검색어·열·정렬을 링크에 담습니다.
    columns = "!('@timestamp',uuid,parent_uuid,sequence,log.level,message)"
    sort = "!(!(uuid,asc),!(sequence,asc))" if grouped else "!(!('@timestamp',asc))"
    state = "(index:'titan-local-logs',columns:" + columns + ",sort:" + sort + ",query:(language:kuery,query:'" + query + "'))"
    return KIBANA + "/app/discover#/?_g=" + quote("(time:(from:now-7d,to:now))", safe="") + "&_a=" + quote(state, safe="")


def main():
    report_path = RUNTIME / "smoke-result.json"
    if not report_path.exists():
        raise SystemExit("먼저 python3 dev/smoke.py를 실행하세요.")
    report = json.loads(report_path.read_text())
    root = report["retryTradeRootUuid"]
    source, rows = wait_matching_documents(root)
    assert_same_logs(source, rows)
    groups = defaultdict(list)
    for row in rows:
        assert isinstance(row["sequence"], int), "sequence는 숫자여야 합니다."
        groups[row["uuid"]].append(row["sequence"])
    for numbers in groups.values():
        assert numbers == sorted(set(numbers)), "실행 내 중복 또는 순서 오류"
    for execution in report["retryExecutionUuids"]:
        children = [row for row in rows if row["uuid"] == execution]
        assert children and all(row.get("parent_uuid") for row in children)
    print(f"PASS: 재시도 흐름 {len(rows)}개 로그, {len(groups)}개 실행 UUID, 숫자 순서·부모 연결·원본 내용 일치")

    batch_root = report["balanceBatchRootUuid"]
    batch_source, batch_rows = wait_matching_documents(batch_root)
    assert any(row["message"].startswith("BALANCE_BATCH_COMPLETED") for row in batch_source)
    assert_same_logs(batch_source, batch_rows)
    batch_groups = defaultdict(list)
    for row in batch_rows:
        assert isinstance(row["sequence"], int)
        batch_groups[row["uuid"]].append(row["sequence"])
        if row["uuid"] != batch_root:
            assert row["parent_uuid"] == batch_root
    for numbers in batch_groups.values():
        assert numbers == sorted(set(numbers))
    print("PASS: 정기 점검의 루트·항목별 실행 UUID와 커밋 후 완료 로그 수집")

    tls = ssl.create_default_context(cafile=RUNTIME / "certs/localhost.crt")
    with urlopen("https://localhost:18443/actuator/health", context=tls, timeout=10) as response:
        fresh_root = response.headers["X-Header-Token"]
    fresh = wait_documents(fresh_root, 2)
    assert any(row["message"].startswith("HTTP_STARTED") for row in fresh)
    assert any(row["message"].startswith("HTTP_DISPATCH_FINISHED") for row in fresh)
    print("PASS: 새 HTTPS 요청의 시작·종료 로그가 자동 수집됨")
    links = {
        "rootUuid": root,
        "balanceBatch": discover_link('root_uuid : "' + batch_root + '"', True),
        "flow": discover_link('root_uuid : "' + root + '"', False),
        "executions": discover_link('root_uuid : "' + root + '"', True),
        "oneExecution": discover_link('uuid : "' + report["retryExecutionUuids"][0] + '"', True)}
    (RUNTIME / "kibana-links.json").write_text(json.dumps(links, indent=2) + "\n")
    print("검색 링크: dev/runtime/kibana-links.json")


if __name__ == "__main__":
    main()
