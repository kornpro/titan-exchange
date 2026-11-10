# 서버와 데이터가 늘어날 때의 점검

운영자는 앱을 2대에서 10대로 늘리기 전에 DB 연결 수를 더해야 합니다.
앱마다 풀 10개와 전용 연결 2개를 쓴다면 2대는 24개, 10대는 120개입니다.
DB 한도가 100이고 관리용 20개를 남기면 사용할 수 있는 것은 80개입니다. 10대를 그냥 켜면 예산을 넘습니다.

## 먼저 화면 보기

기존 앱에서 관리자를 로그인하고 `https://localhost:18443/admin/capacity`를 엽니다.
ORDER_READ 권한이 필요합니다. 이번 변경으로 실행 중인 앱을 자동 재시작하지 않습니다.

1. 실제 관측: PostgreSQL 통계의 추정 행수 상위 50개 테이블·인덱스 포함 크기를 봅니다.
2. 파티션: UTC 이번 달과 다음 두 달, 6종 부모에 대한 18개 이름·부모 연결·실제 범위를 확인합니다.
3. 계산: `assumptions.json` 내용을 붙여 넣고 실제 계획값으로 바꿉니다.

통계는 정확한 COUNT가 아니며 전체 DB 사용량도 아닙니다. 통계 갱신 시각도 확인합니다.
DB 조회는 문장당 3초 제한, 앱당 30초 캐시이며 실패도 캐시합니다. 실패하면 UNAVAILABLE로 표시합니다.
파티션이 연결되어 있어도 실제 날짜 범위를 함께 확인해야 합니다.
누락분은 기존 `db/operations/create_partitions.sql`로 준비합니다. 화면이 파티션을 생성하거나 금융 자료를 삭제하지 않습니다.

## 계산 입력 뜻

예제 숫자는 실측치나 권장 운영값이 아닙니다. 특히 measuredCommandsPerSecond=0을 그대로 두면 미측정입니다.

| 입력 | 뜻과 단위 |
|---|---|
| apps | 같은 자원을 사용하는 전체 앱 수. 대기 앱 포함 |
| dbPoolPerApp | 앱 하나의 DB 풀 최대 연결 |
| dedicatedConnectionsPerApp | 풀 밖의 전용 연결 수. 엔진 소유권·Kafka 발행 등 실제 구성 확인 |
| dbMaxConnections / dbReservedConnections | DB 전체 연결 한도 / 관리·복제 등으로 제외할 연결 |
| externalWorkersPerApp / externalConcurrencyLimit | 특정 외부 기관의 앱당 호출 슬롯 / 전체 동시 호출 계약 한도 |
| peakCommandsPerSecond | 주문·취소·입출금·정산 등을 합친 예상 초당 금융 명령 |
| measuredCommandsPerSecond | 같은 환경·업무 혼합·지연 목표에서 검증한 단일 엔진 처리율. 모르면 0 |
| headroomPercent | 측정 처리율에서 남겨 둘 여유 비율(1~99%) |
| queueCapacity / maxQueueWaitMillis | 큐 공간 / 목표 큐 대기 ms |
| averageRecordsPerSecond | 선택한 데이터 묶음의 평균 초당 기록 수. 주문당 원장 여러 건을 포함해 산정 |
| bytesPerRecord / indexPercent | 기록 평균 byte / 본문 대비 인덱스 추가 비율 |
| retentionDays / storageCopies | 보관 일수 / 주·복제본 합친 복사본 수 |
| storageBudgetGiB | 위 복사본 전체의 데이터 예산. GiB=2^30 byte |
| eventIngressPerSecond / eventDrainPerSecond | 정상 유입 / 복구 중 소비 처리율(초당 건) |
| outageSeconds / eventRetentionSeconds | 소비 중단 시간 / 이벤트 보관 시간(초) |

계산 결과 WITHIN_ASSUMPTION은 '입력 가정 안에 있다'는 뜻입니다. 운영 승인이나 SLO 통과가 아닙니다.
EXCEEDED는 하나 이상 예산 초과, UNMEASURED는 엔진 실측 부재입니다. 큐 배출 예상은 p99가 아닙니다.
WAL·백업·임시 정렬·재생 보관 파일은 데이터 예산과 별도로 더해야 합니다.

API: GET `/admin/capacity/inventory`, POST `/admin/capacity/plan`(같은 JSON).
로그인 세션·권한과 POST CSRF 토큰이 필요합니다. 계산은 설정을 변경하지 않습니다.

## 재현 검증

JDK25, Python3, Docker와 postgres:18.1 이미지가 필요합니다. 기존 개발 DB에는 접속하지 않습니다.

```sh
python3 dev/scale/verify.py
```

자기가 만든 임시 DB만 사용하고 종료 시 제거합니다. 일반 테스트·빌드 → 관리자 화면과 공유 예약/인계 → 일정 요청률 HTTP 순으로 실행합니다.
다른 부하 측정이나 Gradle 작업과 동시에 실행하지 마세요. CPU·메모리 경합이 결과에 영향을 줍니다.

- 로그: `build/reports/scale/step-1.log`부터 `step-3.log`
- HTTP 관측: `build/reports/fixed-rate-http/`
- DB 테스트: `build/reports/tests/databaseTest/`

HTTP 검증은 한 시장·짧은 부하·큐 2의 과부하 실습입니다. 예정 요청·보낸 요청·발생기 누락·서버 거절·최종 정합성을 따로 기록합니다.
대규모 처리량 인증이나 운영 서버 대수 산정 결과로 쓰지 않습니다. 프로토타입은 기존 제품 금융 엔진과 별도입니다.

대용량 SQL 검증은 기존 `dev/performance/README.md`, 다중 앱·복제 인프라의 장애 실습은 `dev/ha/cluster/README.md`를 이어 읽습니다.
설계 결정·데이터 보존 표·증설/축소/복구 순서는 문서 저장소 `development/performance-ha/scale-completion.md`에 있습니다.
