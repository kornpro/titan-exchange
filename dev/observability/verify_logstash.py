"""합성 로그로 Logstash 경유·추적 필드·재전송 중복 방지를 확인합니다.

--recovery는 로컬 Elasticsearch를 잠시 멈추고 Logstash를 강제 종료하고 Filebeat를 잠시 멈춥니다.
거래 DB나 주문은 변경하지 않습니다. 로그 서비스 전용 장애 실습입니다.
"""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import subprocess
import time
from urllib.error import URLError
from uuid import uuid4

from setup import call, SEARCH

ROOT = Path(__file__).resolve().parents[2]
RUNTIME = ROOT / 'dev/runtime'
LOGSTASH = 'http://localhost:19600'


def services(*args):
    subprocess.run([str(ROOT / 'dev/observability/services.sh'), *args], check=True)


def pipeline():
    return call(LOGSTASH + '/_node/stats/pipelines/main')['pipelines']['main']


def wait_for(description, check, seconds=120):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            value = check()
            if value:
                return value
        except (URLError, OSError, KeyError):
            pass
        time.sleep(1)
    raise AssertionError(description + ' 시간 초과')


def make_events():
    root = str(uuid4())
    timestamp = datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%S') + '.123456789Z'
    events = []
    for execution in (root, str(uuid4()), str(uuid4())):
        for sequence in (1, 2):
            event = {
                '@timestamp': timestamp, 'service.name': 'titan-exchange',
                'log.level': 'INFO', 'log.logger': 'titan.logstash.probe',
                'process.pid': os.getpid(), 'root_uuid': root, 'uuid': execution,
                'sequence': sequence,
                'message': 'LOGSTASH_PROBE ' + execution + ' ' + str(sequence),
            }
            if execution != root:
                event['parent_uuid'] = root
            events.append(event)
    return root, events


def write_events(path, events):
    with path.open('a', encoding='utf-8') as output:
        for event in events:
            output.write(json.dumps(event, ensure_ascii=False) + '\n')


def search(root):
    response = call(SEARCH + '/titan-logs-*/_search', {
        'size': 100, 'track_total_hits': True,
        'query': {'term': {'root_uuid': root}},
        'sort': [{'uuid': 'asc'}, {'sequence': 'asc'}],
    })
    hits = response['hits']
    assert hits['total']['value'] < 100, '예상보다 많은 검증 로그'
    return hits['hits']


def assert_events(root, events):
    def collected():
        rows = search(root)
        return rows if len(rows) >= len(events) else None

    hits = wait_for('검증 로그 색인', collected)
    assert len(hits) == len(events), '재전송으로 문서 수가 증가했습니다.'
    expected = {(event['uuid'], event['sequence']): event for event in events}
    for hit in hits:
        row = hit['_source']
        original = expected[(row['uuid'], row['sequence'])]
        assert isinstance(row['sequence'], int), '숫자 순번이 아닙니다.'
        for key in ('root_uuid', 'uuid', 'sequence', 'message'):
            assert row[key] == original[key], '필드 변경: ' + key
        # 현재 Beats 전달에서는 시각이 밀리초 정밀도로 직렬화됩니다.
        expected_time = original['@timestamp'][:23] + 'Z'
        assert row['@timestamp'] == expected_time, '발생 시각 변경'
        assert row.get('parent_uuid') == original.get('parent_uuid'), '부모 관계 변경'
        assert 'titan-logstash' in row.get('tags', []), 'Logstash 경유 표식 없음'
    return {hit['_id'] for hit in hits}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--recovery', action='store_true')
    args = parser.parse_args()
    status = pipeline()
    assert status['queue']['type'] == 'persisted', '디스크 큐가 아닙니다.'
    root, events = make_events()
    directory = RUNTIME / 'jwks-logs'
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / ('logstash-probe-' + root + '.log')
    write_events(path, events)
    ids = assert_events(root, events)
    print('PASS: Logstash 경유, 루트/부모/실행 UUID, 숫자 순번, 발생 시각(밀리초) 일치', flush=True)

    before = pipeline()['events']['out']
    write_events(path, events)
    wait_for('재전송 처리', lambda: pipeline()['events']['out'] >= before + len(events))
    call(SEARCH + '/titan-logs-*/_refresh', method='POST')
    assert assert_events(root, events) == ids, '재전송 문서 ID 변경'
    print('PASS: 같은 로그 재전송 뒤 문서 수·문서 ID 유지', flush=True)

    recovery_root = None
    if args.recovery:
        recovery_root, recovery_events = make_events()
        recovery_path = directory / ('logstash-probe-' + recovery_root + '.log')
        try:
            services('stop', 'elasticsearch')
            received_before = pipeline()['events']['in']
            write_events(recovery_path, recovery_events)
            def accepted_but_not_delivered():
                counts = pipeline()['events']
                # PQ에서 읽어 출력 재시도 중인 이벤트는 unread queue 건수에서 빠집니다.
                return (counts['in'] >= received_before + len(recovery_events)
                        and counts['out'] < counts['in'])

            wait_for('장애 중 디스크 큐 수신', accepted_but_not_delivered)
            # 재시작 후 Filebeat가 다시 보낸 로그를 PQ 복구로 오인하지 않도록 중지합니다.
            services('stop', 'filebeat')
            services('kill', '-s', 'SIGKILL', 'logstash')
            services('start', 'elasticsearch', 'logstash')
            wait_for('Logstash 복구', pipeline, seconds=180)
            assert_events(recovery_root, recovery_events)
        finally:
            # 실패하더라도 로컬 검색 서버·파이프라인·수집기를 다시 켭니다.
            services('start', 'elasticsearch', 'logstash', 'filebeat')
        print('PASS: Elasticsearch 중단 중 수신 → Logstash 강제 종료 → 디스크 큐 복구·색인', flush=True)

    report = {'rootUuid': root, 'logCount': len(events), 'recoveryRootUuid': recovery_root,
              'logstashVersion': call(LOGSTASH)['version']}
    (RUNTIME / 'logstash-verification.json').write_text(json.dumps(report, indent=2) + '\n')
    print('결과: dev/runtime/logstash-verification.json', flush=True)


if __name__ == '__main__':
    main()
