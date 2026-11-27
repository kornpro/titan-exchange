# 주문·체결·운영 이력 조회 측정

Docker를 실행한 뒤 저장소 루트에서 실행합니다. Python 표준 라이브러리만 사용합니다.

```sh
python3 dev/performance/orders.py --rows 100000
python3 dev/performance/orders.py --rows 1000000
python3 dev/performance/trades.py --rows 1000000
python3 dev/performance/audit.py --rows 1000000
python3 dev/performance/outbox.py --rows 1000000
python3 dev/performance/outbox.py --rows 100000 --same-time
python3 dev/performance/reconciliation.py --rows 1000000
python3 dev/performance/reconciliation.py --rows 1000000 --same-time
python3 dev/performance/batches.py --rows 1000000 --same-time
python3 dev/performance/batches.py --rows 1000000
python3 dev/performance/issues.py --rows 1000000
```

각 실행은 PostgreSQL 18.1 컨테이너를 새로 만듭니다. 외부 DB 주소를 받지 않고 네트워크·호스트 포트를 연결하지 않습니다. 컨테이너 이름은 매번 무작위이며 종료 시 해당 컨테이너와 데이터 볼륨만 삭제합니다. 기존 개발 PostgreSQL·관리자 화면·Kibana의 데이터를 사용하지 않습니다. 실행 중에는 최대 CPU 2개·메모리 2GiB와 데이터 저장 공간을 사용합니다. 강제 종료(SIGKILL)나 Docker 종료 시에는 화면에 출력한 컨테이너 이름으로 남은 자원을 확인해야 합니다.

아래는 주문 측정 흐름입니다.

1. 현재 저장소의 모든 migration SQL을 번호순으로 실행합니다. Flyway 실행 자체를 검증하는 도구는 아닙니다.
2. 101개 고객을 만들고 한 고객에게 전체 주문의 절반, 다른 100명에게 나머지를 분배합니다.
3. 합성 주문과 참조 데이터를 넣고 통계를 갱신합니다. 주문은 전부 취소 상태이며 원장·체결 데이터는 없습니다. 이 데이터로 금융 정합성을 검증하면 안 됩니다.
4. 실제 `CustomerHistoryMapper.xml`의 `findOrders`를 읽어 기간만 있는 첫 페이지와 90% 깊이 커서 페이지를 측정합니다. 고객 권한 조건과 반환 컬럼도 포함합니다.
5. 1회 워밍업 후 기본 5회 실행하고 중앙값·최소·최대·모든 실행 계획을 저장합니다. 결과 51건의 ID와 정렬 순서도 기준 조회와 대조합니다.

체결 측정은 참조 데이터용 주문 1만 건을 먼저 준비한 뒤 `--rows`개 체결과 그 두 배의 고객별 체결 목록을 생성합니다. 대상 고객은 모든 체결에 매수·매도로 번갈아 참여합니다. 1월·2월에 데이터를 넣고 실제 `findTrades` SQL을 실행하며 ID·정렬·자신의 주문·매수/매도·수수료를 대조합니다. 12월·3월의 빈 파티션이 측정 계획에서 실행되면 실패합니다. 참조 주문 상태·원장과 체결 합계의 정합성은 재현하지 않습니다.

결과는 무시 목록에 포함된 `dev/runtime/performance/<컨테이너 이름>/report.json`에 남습니다. DB 버전, Docker 자원, 데이터 건수, SQL, 소스·Mapper·migration·seed 식별 정보, 실행 시간, 읽은 블록 수를 확인할 수 있습니다. 컨테이너는 결과 저장 후 삭제됩니다.

`--rows`는 1만~100만, `--samples`는 3~20입니다. 서버 쿼리는 5분 제한을 둡니다. 커서 준비와 정답 대조에만 OFFSET을 쓰며 측정 SQL에는 OFFSET이 없습니다.

이 측정은 **워밍업된 DB에서 단일 고객의 선택 검색 조건 없는 이력 SQL 실행 시간**입니다. MyBatis의 값을 SQL 리터럴로 치환하여 측정하므로 JDBC prepared statement의 일반 계획, HTTP·인증·네트워크·동시 쓰기 지연을 포함하지 않습니다. 운영 지연 목표나 처리량을 보장하지 않습니다. 선택 조건이 있는 검색, 적은 이력을 가진 고객, 원장·대사 이력, 콜드 캐시와 강제 종료 복구는 별도 검증 대상입니다.

읽는 순서는 `orders.py`, `trades.py`, `audit.py`, `outbox.py` → 공통 `history.py`의 `main()` → `seed-orders.sql` / `seed-trades.sql` → `history_sql()` → `measure()`입니다. 상세 결과는 문서 저장소의 `development/query-performance-guide.md`, `development/trade-query-performance-guide.md`에 기록합니다.

감사 기록은 절반이 같은 root UUID인 극단적인 분포에서 실제 `AdminAuditMapper.findByRoot`를 실행합니다. 1월·2월 데이터에 대해 기간 밖 12월·3월 파티션을 읽지 않는지도 확인합니다. 하나의 UUID에 수십만 건이 모이는 것이 일반적이라는 뜻은 아닙니다.

실패 알림은 성공 90%·실패 10%의 분포에서 실제 `AdminOutboxMapper.failed`를 실행합니다. `--same-time`은 생성 시각을 모두 같게 하여 한 시각에 많은 실패 기록이 쌓이는 경우를 재현합니다. 알림을 발송하지 않으며 실제 거래 정합성을 재현하는 데이터가 아닙니다. 두 운영 조회는 오래된 시각·ID부터 읽고, ID·정렬 순서를 기준 조회와 대조합니다. 관리자 로그인·읽기 권한은 이 단일 SQL 측정에 포함되지 않으며 별도 HTTP 통합 테스트가 검증합니다.

운영 이력의 결과와 설명은 문서 저장소의 `development/operations-query-performance-guide.md`를 참고하세요.

잔고 대사 이력은 실제 `BalanceRunMapper.history`를 측정합니다. 전체의 절반은 한 계정의 QUOTE 자산이며 나머지는 다른 계정·자산 또는 기간 밖 기록입니다. 기간은 시작 이상·끝 미만입니다. `--same-time`은 대상 기록의 시각을 모두 같게 만듭니다. 첫 페이지와 90% 깊이 페이지의 51개 ID·순서·계정·자산·비교 금액을 대조하고, 인덱스 외 추가 정렬이 발생하면 실패합니다. 금액을 수정하거나 원장을 합산하지 않으므로 대사 실행 비용을 측정하는 도구는 아닙니다.

결과와 수정 이유는 문서 저장소의 `development/reconciliation-query-performance-guide.md`에 기록합니다.

정기 점검 이력은 `batches.py`에서 실제 `BalanceBatchMapper.history`를 측정합니다. 절반은 기간 안, 나머지는 시작 직전과 끝 경계에 둡니다. `--same-time`은 기간 안의 회차를 같은 시작 시각에 집중합니다. 불일치 목록은 `issues.py`에서 실제 `BalanceBatchMapper.issues`를 읽습니다. 두 회차에 데이터를 나누고 계정별 BASE 불일치와 QUOTE 점검 오류를 만듭니다. 계정 UUID와 자산을 함께 대조하여 같은 계정의 다음 자산이 누락되거나 다른 회차가 섞이면 실패합니다.

두 도구 모두 첫 페이지·90% 깊이·두 번째 페이지·첫 행 다음 페이지를 검증합니다. 회차 상태·집계 건수, 불일치 비교 금액·오류 코드·NULL 값도 대조하며 추가 Sort가 생기면 실패합니다. 별도 회차 실행이나 잔고 변경은 없습니다. 합성 회차의 같은 시각 집중은 정렬 경계 검증이며 실제 스케줄 실행 빈도와 다릅니다. 조치 메모·배치의 계정 순회·원장 합산 비용은 별도 범위입니다.

입출금 검사 이력은 `python3 dev/performance/transfer_history.py --rows 1000000 --samples 5`로 측정합니다. `--same-time`으로 같은 시각 집중 분포도 검사합니다. 회차·결과·메모 각각 100만 건(총 300만 건)을 생성하며 실제 Mapper의 회차, 전체 결과, 불일치·실패 결과, 메모 SQL을 사용합니다. 첫 페이지·두 번째·첫 행 다음·90% 깊이·끝 3건의 전체 반환 값과 순서를 비교합니다. 실행된 Seq Scan, 추가 Sort, 과도한 필터 제거가 있으면 실패합니다. 합성 데이터는 조회 검증 전용이며 실제 거래나 외부 알림을 실행하지 않습니다. 자세한 결과와 범위는 문서 저장소의 `development/transfer-history-performance-guide.md`에 기록합니다.

## 실제 거래의 객체 할당·GC 조사

JDK25와 Docker 준비 후 `python3 dev/performance/trading_allocation.py`를 실행합니다.
격리 PostgreSQL에서 8클라이언트·10초 HTTP 거래와 최종 정합성 검사를 실행하며,
JFR 표본과 GC 요약을 `build/reports/trading-allocation`에 저장합니다.
원본 기록은 로컬에만 두며 재실행하면 덮어씁니다. 다른 Gradle 실행과 겹치지 마세요.
할당 표본의 가중치는 정확한 전체 할당량이나 주문당 비용이 아닙니다.


## 2026-11-27 동일 자원 튜닝 비교

orders/trades/audit/outbox/reconciliation/batches/issues는 CPU2개·2GiB에서 기본 설정과 `--tuned` 설정을 비교합니다. 튜닝 값은 `dev/postgres/settings.conf`를 공유합니다. 예: `python3 dev/performance/trades.py --rows 1000000 --samples 5 --tuned`. 메모리 한도를 같은 값으로 맞추고 개별 실행을 순차 수행합니다. 다른 성능 검사·빌드와 동시에 실행하지 않습니다. 기준 migration은 V46 이후이며 외래 키 제거 자체의 전후 비교와 혼동하지 않습니다.
