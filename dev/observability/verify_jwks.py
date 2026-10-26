"""완료된 격리 검증 로그를 Filebeat로 수집하고 원본·검색 결과를 비교합니다."""
import argparse
import hashlib
import json
from pathlib import Path
from verify import RUNTIME, wait_documents, signature, discover_link


def selected_rows(path):
    rows = []
    for line in path.read_text().splitlines():
        if line.startswith("{"):
            row = json.loads(line)
            if row.get("service", {}).get("name") == "titan-exchange":
                rows.append(row)
    roots = {row["root_uuid"] for row in rows
             if row.get("message", "").startswith("JWKS_FETCH_")}
    selected = [row for row in rows if row.get("root_uuid") in roots]
    if not roots:
        raise ValueError("공개키 조회 로그가 없는 실행입니다.")
    return selected


def verify_trace(source, indexed):
    if sorted(map(signature, source)) != sorted(map(signature, indexed)):
        raise ValueError("공개키 조회 원본·색인 로그 불일치")
    numbers = [row["sequence"] for row in indexed]
    if any(type(number) is not int for number in numbers) or numbers != sorted(set(numbers)):
        raise ValueError("sequence 숫자 정렬·중복 검사 실패")
    starts = [row for row in indexed if row["message"].startswith("HTTP_STARTED")]
    ends = [row for row in indexed if row["message"].startswith("HTTP_DISPATCH_FINISHED")]
    fetches = [row for row in indexed if row["message"].startswith("JWKS_FETCH_")]
    if not starts or not ends or not fetches:
        raise ValueError("요청 시작·조회·종료 로그 누락")
    for row in fetches:
        if not starts[0]["sequence"] < row["sequence"] < ends[-1]["sequence"]:
            raise ValueError("조회 로그 순서 오류")
        if row["uuid"] != row["root_uuid"]:
            raise ValueError("동기 요청 UUID 연결 오류")
        if row["message"].startswith("JWKS_FETCH_FAILED") and ends[-1]["message"] != "HTTP_DISPATCH_FINISHED status=401":
            raise ValueError("조회 실패와 401 응답 연결 오류")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("rehearsal", type=Path, help="PASS 상태의 dev/runtime/staging/roles-* 디렉터리")
    args = parser.parse_args()
    rehearsal = args.rehearsal.resolve()
    if rehearsal.parent != (RUNTIME / "staging").resolve() or not rehearsal.name.startswith("roles-"):
        raise ValueError("로컬 역할 검증 디렉터리만 지원합니다.")
    result = json.loads((rehearsal / "result.json").read_text())
    if result.get("status") != "PASS":
        raise ValueError("완료된 PASS 검증만 수집합니다.")
    destination = RUNTIME / "jwks-logs"
    destination.mkdir(exist_ok=True)
    report = {"status": "PASS", "rehearsal": rehearsal.name, "traces": [], "source_sha256": {}}
    for stage in ("trade", "restart-replay"):
        source_file = rehearsal / (stage + ".log")
        report["source_sha256"][stage] = hashlib.sha256(source_file.read_bytes()).hexdigest()
        rows = selected_rows(source_file)
        content = "".join(json.dumps(row, ensure_ascii=False) + "\n" for row in rows)
        output = destination / (rehearsal.name + "-" + stage + ".log")
        if not output.exists() or output.read_text() != content:
            output.write_text(content)
        for root in sorted({row["root_uuid"] for row in rows}):
            source = [row for row in rows if row["root_uuid"] == root]
            indexed = wait_documents(root, len(source))
            verify_trace(source, indexed)
            messages = [row["message"] for row in indexed if row["message"].startswith("JWKS_FETCH_")]
            report["traces"].append({"stage": stage, "uuid": root, "logs": len(indexed),
                                     "fetches": messages,
                                     "kibana": discover_link('uuid : "' + root + '"', True)})
    (RUNTIME / "jwks-kibana-result.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print("PASS: Filebeat 수집·원본 일치·숫자 순서·401 연결", len(report["traces"]), "개 UUID")
    print("결과·검색 링크: dev/runtime/jwks-kibana-result.json")


if __name__ == "__main__":
    main()
