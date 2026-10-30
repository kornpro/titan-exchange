"""로컬 검색 스키마와 Kibana 데이터 보기를 준비합니다. 거래 DB는 변경하지 않습니다."""
import json
from pathlib import Path
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

HERE = Path(__file__).resolve().parent
SEARCH = "http://localhost:19200"
KIBANA = "http://localhost:15601"


def call(url, data=None, method=None):
    body = None if data is None else json.dumps(data).encode()
    req = Request(url, data=body, method=method,
                  headers={"Content-Type": "application/json", "kbn-xsrf": "titan-local"})
    with urlopen(req, timeout=10) as response:
        return json.load(response)


def wait_ready():
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            status = call(KIBANA + "/api/status")
            if status["status"]["overall"]["level"] == "available":
                return
        except (HTTPError, URLError, OSError):
            pass
        time.sleep(1)
    raise RuntimeError("Kibana가 준비되지 않았습니다. services.sh logs kibana로 확인하세요.")


def prepare_data_view():
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            try:
                call(KIBANA + "/api/data_views/data_view/titan-local-logs")
            except HTTPError as error:
                if error.code != 404:
                    raise
                call(KIBANA + "/api/data_views/data_view", {"data_view": {
                    "id": "titan-local-logs", "title": "titan-logs-*", "name": "Titan 로컬 거래 로그",
                    "timeFieldName": "@timestamp", "allowNoIndex": True}})
            return
        except HTTPError as error:
            # 상태 API가 준비되어도 데이터 보기 API는 잠시 준비 중일 수 있습니다.
            if error.code != 503:
                raise
        except (URLError, OSError):
            pass
        time.sleep(1)
    raise RuntimeError("Kibana 데이터 보기 준비 시간 초과. services.sh logs kibana로 확인하세요.")


def main():
    call(SEARCH + "/_index_template/titan-local-logs", json.loads((HERE / "template.json").read_text()), "PUT")
    # 템플릿 변경은 새 인덱스에만 적용되므로 기존 일별 인덱스에도 새 필드를 추가합니다.
    try:
        call(SEARCH + "/titan-logs-*/_mapping", {"properties": {
            "tags": {"type": "keyword"}}}, "PUT")
    except HTTPError as error:
        if error.code != 404:
            raise
    wait_ready()
    prepare_data_view()
    print("검색 스키마·데이터 보기 준비 완료")


if __name__ == "__main__":
    main()
