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
