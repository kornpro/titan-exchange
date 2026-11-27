"""현재 운영자 화면에 실제 노출된 조회 링크를 읽기 전용으로 점검합니다."""
from collections import deque
from html.parser import HTMLParser
import json
from urllib.parse import urlsplit

from smoke import APP, RUNTIME, admin_login, request


class Links(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.paths = []
        self.feed(html)

    def handle_starttag(self, tag, attributes):
        if tag != "a":
            return
        href = dict(attributes).get("href", "")
        target = urlsplit(href)
        if not target.netloc and target.path.startswith("/admin") and "logout" not in target.path:
            self.paths.append(href)


def main():
    client = admin_login()
    pending = deque(["/admin"])
    visited = set()
    results = []
    while pending and len(visited) < 120:
        path = pending.popleft()
        if path in visited:
            continue
        visited.add(path)
        status, html = request(client, APP + path)
        results.append({"path": path, "status": status})
        if status == 200:
            for linked in Links(html).paths:
                # 모든 페이지 번호를 따라가는 대신, 각 화면과 현재 보이는 상세 링크를 확인합니다.
                if "cursor=" not in linked and linked not in visited:
                    pending.append(linked)
    unvisited = sorted(set(pending) - visited)
    report = {"pages": results, "unvisited": unvisited, "limit": 120}
    (RUNTIME / "admin-pages-smoke.json").write_text(json.dumps(report, indent=2) + "\n")
    failures = [row for row in results if row["status"] != 200]
    print(f"관리자 조회 화면 {len(results)}개 확인")
    if failures:
        raise AssertionError(json.dumps(failures, ensure_ascii=False))
    if unvisited:
        raise AssertionError(f"조회 한도 때문에 {len(unvisited)}개 링크를 아직 확인하지 못했습니다.")
    print("PASS: 노출된 관리자 조회 링크 (최대 120개, POST 조작 제외)")


if __name__ == "__main__":
    main()
