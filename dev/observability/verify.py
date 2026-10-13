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
    source = []
    for line in (RUNTIME / "app.log").read_text().splitlines():
        try:
            row = json.loads(line)
        except ValueError:
            continue
        if row.get("root_uuid") == root and "sequence" in row:
            source.append(row)
    assert source, "실습 로그가 없습니다. smoke.py를 다시 실행하세요."
    rows = wait_documents(root, len(source))
    assert sorted(map(signature, rows)) == sorted(map(signature, source)), "원본과 색인 로그 불일치"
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
    batch_source = []
    for line in (RUNTIME / "app.log").read_text().splitlines():
        try:
            row = json.loads(line)
        except ValueError:
            continue
        if row.get("root_uuid") == batch_root and "sequence" in row:
            batch_source.append(row)
    assert any(row["message"].startswith("BALANCE_BATCH_COMPLETED") for row in batch_source)
    batch_rows = wait_documents(batch_root, len(batch_source))
    assert sorted(map(signature, batch_rows)) == sorted(map(signature, batch_source))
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
