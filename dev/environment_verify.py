"""실행 중인 로컬 환경 검사. 분석 선택 시 가상 PURCHASE 사건 한 건을 남깁니다."""
import argparse
import json
import os
from pathlib import Path
import ssl
import subprocess
import time
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parent.parent
RUNTIME = ROOT / "dev/runtime"


def read(url, body=None, headers=None, tls=None):
    request = Request(url, data=body, headers=headers or {})
    with urlopen(request, context=tls, timeout=10) as response:
        return response.read().decode()


def command(*args):
    return subprocess.check_output(args, cwd=ROOT, text=True, timeout=90)


def purchase_count():
    sql = ("SELECT sum(version) FROM analytics.minute_metrics FINAL "
           "WHERE pipeline='titan-analytics-v1' AND scope='all' "
           "AND category='PURCHASE' AND dimension='BOOK' AND unit='KRW'")
    result = read("http://127.0.0.1:18123/", sql.encode(),
                  {"X-ClickHouse-User": "analytics",
                   "X-ClickHouse-Key": os.environ["ANALYTICS_PASSWORD"]})
    return int(result.strip())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--features", default="")
    features = set(parser.parse_args().features.split(","))
    checks = []
    tls = ssl.create_default_context(cafile=RUNTIME / "certs/localhost.crt")
    status = json.loads(read("https://localhost:18443/actuator/health/readiness", tls=tls))
    if status["status"] != "UP":
        raise RuntimeError("앱이 아직 준비되지 않았습니다.")
    checks.append("HTTPS app readiness UP")
    issuer = json.loads(read("https://localhost:18444/realms/titan-demo/.well-known/openid-configuration", tls=tls))
    if issuer["issuer"] != "https://localhost:18444/realms/titan-demo":
        raise RuntimeError("인증 서버 issuer 불일치")
    checks.append("Keycloak HTTPS discovery")
    if "redis" in features:
        if command("./dev/services.sh", "exec", "-T", "redis", "redis-cli", "ping").strip() != "PONG":
            raise RuntimeError("Redis ping 실패")
        checks.append("Redis PONG")
    if "kafka" in features:
        topics = command("./dev/services.sh", "exec", "-T", "kafka", "/opt/kafka/bin/kafka-topics.sh",
                         "--bootstrap-server", "kafka:19093", "--list").splitlines()
        if "titan.order-results.v1" not in topics:
            raise RuntimeError("주문 결과 Kafka 토픽 없음")
        checks.append("Kafka order topic")
    if "analytics" in features:
        before = purchase_count()
        executable = str(ROOT / "modules/analytics-example/build/install/analytics-example/bin/analytics-example")
        command(executable, "send")
        for _ in range(60):
            after = purchase_count()
            if after == before + 1:
                break
            time.sleep(1)
        else:
            raise RuntimeError("분석 중복 사건의 실제 저장 결과가 기대한 1건과 다릅니다.")
        time.sleep(3)
        if purchase_count() != before + 1:
            raise RuntimeError("중복 사건이 중복 집계되었습니다.")
        checks.append("Kafka → Streams → ClickHouse: duplicate sample counted once")
    if "logs" in features:
        with urlopen("https://localhost:18443/actuator/health/readiness", context=tls, timeout=10) as response:
            root = response.headers["X-Header-Token"]
        query = {"size": 100, "query": {"term": {"root_uuid": root}}}
        for _ in range(60):
            result = json.loads(read("http://localhost:19200/titan-logs-*/_search",
                                     json.dumps(query).encode(), {"Content-Type": "application/json"}))
            rows = [hit["_source"] for hit in result["hits"]["hits"]]
            messages = [row.get("message", "") for row in rows]
            if (any(m.startswith("HTTP_STARTED") for m in messages)
                    and any(m.startswith("HTTP_DISPATCH_FINISHED") for m in messages)
                    and all("titan-logstash" in row.get("tags", []) for row in rows)):
                break
            time.sleep(1)
        else:
            raise RuntimeError("새 요청의 시작·종료 로그가 Logstash를 거쳐 검색되지 않습니다.")
        read("http://localhost:15601/api/status")
        checks.append("Fresh request → Filebeat → Logstash → Elasticsearch; Kibana HTTP")
    if "data" in features:
        from data.control import status as data_status, sql as data_sql
        snapshot=data_status()
        if not snapshot['primary']['replica'] or any(r['state']!='streaming' for r in snapshot['primary']['replica']):
            raise RuntimeError("조회 복제본이 streaming 상태가 아닙니다")
        if data_sql("SELECT pg_is_in_recovery()",'replica')!='t':
            raise RuntimeError("조회 DB가 복제본이 아닙니다")
        for index in range(2):
            if data_sql("SELECT topology||':'||shard_number||':'||shard_count FROM history.node_identity",'shard'+str(index))!=f'customer-v1-2:{index}:2':
                raise RuntimeError("이력 샤드 식별 정보 불일치")
        checks.append("PostgreSQL streaming replica and two identified history shards")
    report = {"checkedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "checks": checks}
    (RUNTIME / "environment-verification.json").write_text(json.dumps(report, indent=2) + "\n")
    for check in checks:
        print("PASS:", check)
    print("결과: dev/runtime/environment-verification.json")


if __name__ == "__main__":
    main()
