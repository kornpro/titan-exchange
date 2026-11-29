# 로컬 로그 수집

필수 경로는 앱 JSON → Filebeat → Logstash → Elasticsearch → Kibana입니다.
`./dev/observability/start.sh`로 실행하고 `./dev/observability/services.sh stop`으로 데이터 보존 종료합니다.

- `python3 dev/observability/verify_logstash.py`: 합성 로그의 경유·UUID·순번·재전송 확인.
- `python3 dev/observability/verify_logstash.py --recovery`: 로컬 검색 서버 중단과 Logstash 강제 종료 후 PQ 복구. 로그 검색이 잠시 중단되며 거래 DB는 변경하지 않습니다.
- Logstash 상태: http://localhost:19600/_node/stats/pipelines/main
- 큐·DLQ는 `logstash-data` volume에 보존합니다. 삭제·자동 오류 재처리는 하지 않습니다.

[쉬운 설정·교육 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/logstash-guide.md)

# 지속 거래 관측 요약

전용 DB에서 `./gradlew soakTradingTest -PsoakSeconds=600 --no-daemon`을 실행한 뒤 원시 CSV를 읽습니다. 테스트 실행·DB 초기화 조건은 문서 저장소의 `development/soak-trading-guide.md`를 따릅니다.

```sh
python3 dev/observability/summarize_soak.py \
  build/reports/soak-trading/samples.csv --duration 600 --window 120
```

표준 출력은 JSON입니다. 파일을 수정하거나 DB에 접속하지 않습니다. Python 표준 라이브러리만 사용합니다. 구간별 힙 최소·최대·마지막 값, 누적 GC·완료 호출 수의 증가량, 표본에서 본 최대 큐 수와 상태를 보여 줍니다.

마지막 구간은 지정 시간 이후의 마무리 관측을 포함합니다. 누적 지표는 직전 구간의 마지막 관측부터 계산하므로 실제 시작·끝 시각도 함께 기록합니다. 2분 구간은 정확히 120초짜리 원자적 관측이 아니며 샘플 사이를 보간하지 않습니다. 완료 호출 수에는 준비·마무리·중복 호출이 포함되므로 체결 수와 다릅니다.

지정 시간보다 관측이 짧거나 시각이 증가하지 않으면 실패합니다. GC 값 -1은 미지원이므로 증가량을 null로 표시합니다. 누적 지표가 감소하면 오류로 처리합니다. 이 도구는 누수·안정성·운영 합격 여부를 자동 판정하지 않습니다.

[공개키 로그의 Filebeat 수집·Kibana 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-kibana-guide.md): `python3 dev/observability/verify_jwks.py dev/runtime/staging/roles-검증ID`로 완료된 검증 로그를 수집하고 UUID·숫자 순서·최종 응답을 대조합니다.

## 앱과 분석 작업자가 같은 UUID 흐름에 있을 때

`verify.py`는 `app.log`의 ECS 로그와 `analytics-logs/*.json`의 MDC 로그를 함께 원본으로 읽습니다. 두 형식에서 uuid·sequence·message를 같은 모양으로 맞춘 뒤 Elasticsearch 결과와 건수까지 비교합니다. 집합으로 중복을 없애거나 분석 로그를 검색에서 빼지 않습니다. 먼저 `python3 dev/smoke.py`로 새 실습 흐름을 만들고 확인하세요. 원본/색인 보관 기간이 다른 오래된 실습 대신 최신 흐름을 기준으로 합니다.

`python3 -m unittest discover -s dev/observability -p 'test_*.py'`는 혼합 로그, 앱만 있는 환경, 누락·중복·내용 변경의 탐지를 확인합니다.

분석 로그는 늦게 추가될 수 있으므로 검사 중에도 양쪽을 다시 읽습니다. 1초 간격으로 일치하는 동일 결과를 3회 확인한 뒤 완료하며, 90회 안에 일치하지 않으면 실패합니다. 이는 완료된 실습의 현재 수집 범위를 확인하는 검사이며 앞으로 발생할 모든 로그가 끝났다는 신호는 아닙니다.


## Docker 업데이트 후 로그 수집 (2026-11-30)

앱이 새 로그를 써도 수집기가 예전 내용만 읽으면 Kibana에 새 요청이 나타나지 않습니다. 로컬 재시작 확인 중 단일 파일 공유에서 이 현상을 확인했습니다. Docker에는 비밀값이 없는 `dev/runtime/app-logs` 디렉터리만 읽기 전용으로 연결하고 Filebeat는 `/logs/app/app.log`를 읽습니다.

`dev/prepare-app-log.sh`가 기존 app.log를 이 폴더로 보존 이동하고, 기존 `dev/runtime/app.log`는 호환 심볼릭 링크로 유지합니다. 앱 시작/로그 환경 시작에서 자동 호출합니다. 원본과 대상 파일이 동시에 있으면 덮어쓰지 않고 중단합니다. 다른 경로를 가리키는 링크도 자동 수정하지 않습니다.

Docker Desktop 4.31.0에서 4.100.1로 실제 업데이트했습니다. 기존 볼륨을 보존했고 거래소 readiness UP, 다른 프로젝트 MySQL의 테이블 행 수 보존을 확인했습니다. Docker 앱 CPU 관측은 약 100%에서 1% 미만으로 감소했습니다. 첫 30초 새 EPIPE는 0건이었으며 장기 무재발을 보장하는 측정은 아닙니다.

이 Mac에서는 디렉터리 공유만으로 실행 중인 파일의 캐시 문제가 해결되지 않아 Docker 파일 공유 방식을 gRPC FUSE로 전환합니다. 파일 시각 갱신으로 캐시가 일시 해제되는 현상을 확인했으며 이를 주기적으로 실행하는 우회 코드는 넣지 않습니다. 재현 시 Docker 설정의 파일 공유 방식과 새 요청 로그 전달을 함께 확인하세요.

검증 한계: 디렉터리 공유 및 gRPC FUSE 전환 후에도 파일을 연 채 flush만 하는 추가 기록은 컨테이너에서 지연되는 현상이 남았습니다. 격리 검사에서 fsync를 한 경우는 반영됐지만 이를 기본 로그 경로에 강제하지 않았습니다. 따라서 이 변경은 로그 폴더 분리/기존 경로 호환 보완이며 Docker 파일 공유 문제의 완전한 해결로 표시하지 않습니다. 새 요청 로그 자동 수집 검사는 미완료입니다.
