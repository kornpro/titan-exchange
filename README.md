# Titan Exchange

새 계정이나 새 PC로 작업을 이어갈 때는 [AI 인수인계 안내](AI-HANDOFF.md)를 먼저 읽으세요.

**새 PC에서 처음 실행한다면 [설치부터 고객·관리자 로그인까지](dev/START-HERE.md)를 먼저 읽으세요.**

일반 개발 환경은 `./dev/env.sh up --profile full`로 실행합니다.
상태는 `./dev/env.sh status --profile full`, 실제 연결 검사는 `./dev/env.sh verify --profile full`, 종료는 `./dev/env.sh stop --profile full`입니다.
Docker/JDK 등 최초 준비와 기능 선택은 [한 명령 환경 안내](dev/ENVIRONMENT.md)를 보세요. 기존 데이터와 비밀번호는 보존합니다.

코드를 읽을 때는 [전체 모듈의 역할·클래스·실패 처리 설명](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/README.md)부터 보세요. IntelliJ의 각 패키지 `package-info.java`에도 짧은 설명과 링크가 있습니다.

처음 설치하는 경우 [IntelliJ 기준 개발 환경 전체 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/environment/README.md)를 보세요. 설치 → IDE 설정 → 서비스 실행 → 디버깅 → 종료 순서입니다.

새 교육자료: [Rust·거래소·지갑·고성능·복구·VASP를 쉽게 설명한 8개 장](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/handbook/README.md)과 [전체 텍스트본](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/handbook/handbook.txt).

현재 작업 브랜치는 **`codex/low-latency-ha`**입니다. 구간별 시간 측정과 선택형 Redis 공개 시세 캐시를 구현했습니다. Kafka 확정 결과 전달·수신 보관과 Redis 시세 갱신도 추가했습니다. 소비 지연 점검·선택형 Disruptor·기록 재생·로컬 HA 통합·Rust 비교·파트너 API와 모의 T+0 정산까지 구현했으며, 단계별 검증 범위는 진행표를 확인하세요. [전체 계획과 현재 진행](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/README.md), [아주 쉬운 교육 텍스트](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/low-latency-ha.txt)를 먼저 확인하세요. 아래는 기존 v1의 기능과 실행 안내입니다.


읽기 쉬운 Java 기반 현물 거래 시스템의 소스 저장소입니다. 상세 업무·설계 문서는 별도의 [titan-exchange-docs](https://github.com/kornpro/titan-exchange-docs) 저장소에서 관리합니다.

학습·로컬 실습용 v1의 완료 범위와 실행 순서는 [v1 기준 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/v1-overview.md)를 기준으로 확인합니다. v1은 범위 확정 명칭이며 배포 버전은 `0.1.0-SNAPSHOT`입니다.

처음 읽는 분은 [아주 쉬운 전체 설명](https://github.com/kornpro/titan-exchange-docs/blob/main/learning/start-here.txt)부터 보세요. 지갑·주문·원장·출금·로그를 작은 숫자 예시로 설명합니다.

## 기존 v1 구현 범위

- Java 25, Gradle Wrapper 9.1.0, Spring Boot 4.1.1, MyBatis 4.1.0.
- PostgreSQL 18.1, 초기 스키마와 V27까지의 Flyway 마이그레이션.
- `GET /v1/markets`: 명시적인 Mapper XML과 커서 페이징.
- 순수 Java 지정가 체결 계산: 가격·접수 우선, 부분 체결, 자기 체결 방지, 수수료.
- 내부 주문 트랜잭션: 잔고 예약·체결 정산·원장·결과·Outbox를 함께 저장.
- HTTP UUID/MDC, 자식 작업 추적, ECS JSON 로그와 UUID별 증가 순번.
- JWT 검증 후 본인 주문 접수·취소·상세·요청 결과 조회.
- 본인 잔고 조회: 사용 가능·예약·합계와 자산 코드 커서.
- 기간·시장·방향·상태 검색과 주문·체결 목록의 복합 커서 페이징. 인증 설정 전에는 기본 차단합니다.
- 제한된 거래 큐·단일 거래 스레드·메모리 주문장·DB 기반 재시작 복구.
- Outbox 병렬 발송·재시도·만료 복구와 RestClient 연동. 기본 발송 비활성.
- 관리자 OIDC 세션·DB 권한 검사와 Thymeleaf 시장 목록·주문 상세 조회. 기본 비활성.
- 관리자 잔여 주문 취소·사유·권한 재검사·원자적 감사 기록과 기간/UUID 조회.
- 시장 중지·재개: 같은 거래 큐에서 처리하고 감사 기록과 함께 확정.
- 관리자 실패 알림 조회·수동 1회 재시도 예약과 중복 방지·감사 기록.
- 로컬 Keycloak 로그인·서명 JWT·HTTPS 수신 서버를 연결한 전체 업무 실습.
- 로컬 Filebeat·Logstash·Elasticsearch·Kibana 로그 수집과 UUID·숫자 순번 검색.
- 고객 Thymeleaf 거래·입출금 화면, 모의 입출금과 관리자 승인·대사.
- 실제 Bitcoin Core regtest 주소 발급·입금 수집·출금 서명 보관·전파·확정 정산.
- 채굴 비용 원장, 지갑 대사와 정기 점검 이력·경보 등록.
- 관리자 시작 자금 설정: 근거·이유·작성자 이력, 중복·동시 수정 방지, 재시작 없이 점검 반영.
- 운영 자산 연동은 범위 밖입니다. 개시 자금 근거가 없으면 지갑 점검은 BASELINE_REQUIRED를 표시합니다.

## 로컬 화면까지 실행

JDK 25, Docker Compose, Python 3, OpenSSL을 준비하고 JAVA_HOME을 JDK 25로 설정합니다.

```sh
./dev/start.sh
```

고객 화면은 https://localhost:18443/trade, 관리자는 https://localhost:18443/admin 입니다. 생성된 로컬 계정은 `dev/runtime/access.json`에서 확인합니다. 이미 실행 중이면 중복 시작하지 않습니다. 자체 서명 인증서 안내와 regtest·Kibana 연결은 v1 기준 안내를 따릅니다.

## 최소 API만 실행

JDK 25와 Docker가 필요합니다. JAVA_HOME이 JDK 25를 가리키도록 설정합니다.

```sh
export DB_PASSWORD='로컬에서 사용할 비밀번호'
docker compose up -d --wait
./gradlew bootRun
```

다른 터미널에서 `curl 'http://localhost:8080/v1/markets?size=50'`로 확인합니다. 처음에는 시장 데이터가 없어 items가 비어 있습니다. 서비스는 기본적으로 127.0.0.1에서만 접근할 수 있습니다.

`DB_URL`, `DB_USER`, `DB_PASSWORD`, `SERVER_ADDRESS`, `SERVER_PORT`로 설정을 변경합니다. 이미 V1을 수동 적용한 DB 대신 새 전용 개발 DB를 사용하세요. 자동 baseline은 하지 않습니다. 운영 마이그레이션 계정과 실행 계정 분리는 배포 단계에서 적용합니다.

## 빌드와 검증

```sh
./gradlew build
# 사전에 만들어 둔 빈 전용 테스트 DB를 지정합니다.
export TEST_DB_URL='jdbc:postgresql://localhost:5432/titan_test'
export TEST_DB_USER='titan'
export TEST_DB_PASSWORD="$DB_PASSWORD"
./gradlew databaseTest
```

일반 build는 DB 없는 테스트를 수행합니다. databaseTest는 명시적으로 실행하며, Flyway가 스키마를 생성합니다. 테스트는 titan_test가 포함된 전용 DB URL만 받습니다. 운영 DB를 지정하면 안 됩니다.

단위 테스트와 DB·HTTP·실제 regtest 검증은 실행 범위가 다릅니다. 최근 결과와 과거 장애·성능 검증의 근거는 v1 기준 안내 및 개별 문서에서 확인합니다.

자세한 읽기 순서는 [개발 시작 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/getting-started.md)를 참고합니다.

## 파일

| 경로 | 역할 |
|---|---|
| `src/main/resources/db/migration/V1__initial_schema.sql` | 생성 SQL과 한국어 컬럼 설명 |
| `db/operations/create_partitions.sql` | UTC 월별 파티션 생성 |
| `db/operations/read_queries.sql` | MyBatis용 검색·작업 확보 SQL 예시 |
| `db/tests/schema_checks.sql` | 독립 테스트 DB의 제약 검증 |

## 초기 스키마만 별도로 확인

아래는 V1 구조의 독립 실습입니다. 현재 앱의 DB 준비는 Flyway 기반 실행을 사용해야 V2~V27도 적용됩니다.

빈 전용 개발 DB에서 PGHOST/PGPORT/PGUSER/PGDATABASE를 환경에 맞게 설정한 뒤 실행합니다. 운영 DB에 테스트를 실행하지 않습니다.

```sh
psql -v ON_ERROR_STOP=1 -f src/main/resources/db/migration/V1__initial_schema.sql
psql -v ON_ERROR_STOP=1 -v start_month=2026-10-01 -v month_count=4 -f db/operations/create_partitions.sql
psql -v ON_ERROR_STOP=1 -f db/tests/schema_checks.sql
```

read_queries.sql의 `:변수`는 설명용이며 실제 Mapper에서는 `#{변수}`로 바인딩합니다. 테스트 데이터는 ROLLBACK합니다. 파티션 운영 기간은 실제 환경에 맞춰 조정합니다.

## 개발 원칙

검증 → 계산 → 저장 → 주문장 반영 순서를 명시합니다. MyBatis XML, TransactionTemplate, RestClient, 작업별 UUID/MDC를 사용합니다. 의존성 버전과 운영 구성은 구현 시 검증합니다. 비밀값과 기존 프로젝트의 사적 자료는 커밋하지 않습니다.

체결 계산은 [코드 읽기와 예제](https://github.com/kornpro/titan-exchange-docs/blob/main/development/matching-guide.md)를 참고합니다.

정산 저장 흐름은 [잔고·원장·DB 연결 설명](https://github.com/kornpro/titan-exchange-docs/blob/main/development/settlement-guide.md)을 참고합니다. 내부 거래 큐에서 DB 확정 후 메모리 주문장을 갱신합니다. 고객 API는 인증된 주체를 이 큐에 전달합니다. [큐·주문장·복구 설명](https://github.com/kornpro/titan-exchange-docs/blob/main/development/engine-guide.md)을 이어서 읽으세요.

주문 API 설정과 취소 예제는 [인증·취소 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/order-api-guide.md)를 참고하세요. 기본값은 `CUSTOMER_API_ENABLED=false`, `TRADING_ENGINE_ENABLED=false`입니다. 실제 인증 서버 연결과 고객 등록이 있어야 사용할 수 있습니다.

주문·체결 검색은 [커서 페이징 설명](https://github.com/kornpro/titan-exchange-docs/blob/main/development/history-guide.md)을 참고하세요. 기간은 필수이며 최대 31일입니다.

잔고 조회는 [잔고 API 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/balance-guide.md)를 참고하세요. `balances:read` 권한이 필요합니다.

Outbox는 [발송·재시도 설명](https://github.com/kornpro/titan-exchange-docs/blob/main/development/outbox-guide.md)을 참고하세요. 기본 `OUTBOX_ENABLED=false`이며 수신 서버의 중복 처리 방지 계약이 필요합니다.

관리자 화면은 [로그인·권한·조회 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/admin-guide.md)를 참고하세요. `ADMIN_ENABLED=false`가 기본이며 실제 OIDC 서버와 관리자 등록이 필요합니다.

관리자 취소와 감사 기록은 [거래 흐름·실패 처리 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/admin-cancel-guide.md)를 참고하세요. 운영 사용 전 감사 테이블 월별 파티션이 필요합니다.

시장 중지·재개는 [업무 흐름과 복구 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/market-control-guide.md)를 참고하세요. 중지 중에도 기존 주문 취소는 가능합니다.

관리자 실패 알림 조회와 추가 1회 재예약은 [알림 재시도 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/outbox-retry-guide.md)에 정리했습니다.

## 전체 흐름을 직접 실행하기

Docker를 실행하고 JDK 25의 JAVA_HOME을 지정한 뒤 `./dev/start.sh`를 실행합니다. 준비 완료 후 다른 터미널에서 `python3 dev/smoke.py`로 실제 인증·체결·알림·관리자 변경을 확인합니다. 별도 titan_demo DB와 무작위 개발 비밀번호를 사용하며 기존 DB를 초기화하지 않습니다.

실행·로그인·종료 방법은 [로컬 실습 안내](dev/README.md), 상세 업무 흐름은 [통합 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/local-integration-guide.md)를 확인하세요. 관리자 화면은 HTTPS localhost:18443이며 초기 브라우저 접속 시 개발 인증서 확인이 필요할 수 있습니다.

## 로컬 Kibana

거래 서버 실행 후 `./dev/observability/start.sh`를 실행하고 [로컬 Kibana](http://localhost:15601/app/discover)를 엽니다. `python3 dev/observability/verify.py`는 최근 거래 실습의 로그와 검색 결과를 대조하고 바로 열 수 있는 검색 링크를 생성합니다. 먼저 `python3 dev/smoke.py` 실습 결과가 있어야 합니다.

[UUID 검색·정렬·실행·종료 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/kibana-guide.md)를 참고하세요. 관리자와 달리 로컬 Kibana 주소는 HTTP입니다. 운영 Kibana에는 연결하지 않습니다.

### 주문 대사

관리자 **주문 대사** 메뉴에서 주문 ID로 체결 수량·예약 잔고·정산 원장 연결과 합계를 비교합니다. 동일 DB 스냅샷의 읽기 전용 조회입니다. 체결별 계정·자산·잔고 구분·금액도 비교합니다. 계정·자산별 전체 원장 대사는 별도 잔고 대사 메뉴에서 제공합니다. 체결 기록 자체의 가격·수수료 계산 검증은 아직 포함하지 않습니다. [상세 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/reconciliation-guide.md)를 참고하세요.

### 개시 원장과 잔고 대사

개발 시작 자금의 출처를 중복 없이 기록하고, 관리자 **잔고 대사**에서 계정·자산별 사용 가능·예약 잔고를 전체 원장 누적액과 비교합니다. 기존 고객 잔고를 덮어쓰지 않으며, 알려진 초기 금액으로 설명되지 않는 데이터는 보완을 거부합니다. [사용 안내와 보관 전제](https://github.com/kornpro/titan-exchange-docs/blob/main/development/balance-reconciliation-guide.md)를 확인하세요.


잔고 대사 화면에서 OPERATOR는 ‘다시 점검하고 결과 저장’을 사용할 수 있습니다. 과거 결과와 실행자·로그 UUID는 별도로 보존되며, 계정·자산과 최대 31일의 기간으로 50건씩 이력을 조회합니다. 같은 요청 UUID의 재시도는 최초 결과를 반환합니다. 구현은 `BalanceRunService`와 `BalanceRunMapper.xml`, 스키마는 Flyway V7입니다.

정기 잔고 점검과 불일치·실패 목록을 추가했습니다. `RECONCILIATION_ENABLED=true`로 켜며, 개발 실행은 기본 켜짐입니다. 한 항목씩 커밋하고 DB 커서로 중단 지점부터 이어갑니다. 상세 설정과 범위는 문서 저장소의 `development/scheduled-balance-check-guide.md`에 정리했습니다.

운영 홈에서 진행 중·최근 종료 점검의 건수와 시각을 확인합니다. 마지막 처리 기록이 RECONCILIATION_STALE_SECONDS(기본 300초, 최소 60초) 동안 갱신되지 않으면 진행 정체를 의심하도록 표시합니다. 페이지 조회 시 판단하며 점검 상태나 금액은 바꾸지 않습니다.

점검 문제 상세에서 확인 기록·조치 메모를 별도로 남깁니다. 관리자·시각·추적 UUID를 보존하며 동일 요청은 중복 저장하지 않습니다. 원래 점검 결과나 잔고는 변경하지 않습니다.

주문 이력의 대용량 조회는 `python3 dev/performance/orders.py --rows 1000000`으로 측정합니다. 별도 임시 PostgreSQL에서 실제 Mapper의 첫 페이지·깊은 페이지를 비교합니다. 기존 개발 DB를 사용하지 않습니다. [실행 방법과 측정 범위](dev/performance/README.md)를 확인하세요.

체결 이력은 `python3 dev/performance/trades.py --rows 1000000`으로 별도 측정합니다. 월별 파티션·시각+ID 커서와 고객별 매수/매도·수수료를 대조합니다. 서비스 조회는 Java·MyBatis를 유지하며 측정 도구의 공통 실행만 공유합니다.

운영 이력은 `python3 dev/performance/audit.py --rows 1000000`, `python3 dev/performance/outbox.py --rows 1000000`으로 검증합니다. 실패 알림의 동시각 집중은 `--same-time` 옵션을 추가합니다. [측정 안내](dev/performance/README.md)에 데이터 분포와 검증 범위를 설명했습니다.

저장된 잔고 대사 이력은 `python3 dev/performance/reconciliation.py --rows 1000000 --same-time`으로 검증합니다. 계정·자산·기간 필터와 시각+UUID 커서를 대조하고, 불필요한 추가 정렬도 검사합니다. 기존 개발 DB와 잔고는 변경하지 않습니다.

정기 점검 회차와 불일치 목록은 `python3 dev/performance/batches.py --rows 1000000 --same-time`, `python3 dev/performance/issues.py --rows 1000000`으로 검증합니다. 기간 경계·회차 구분·계정과 자산으로 구성한 커서 및 기존 인덱스를 사용하는 정렬을 확인합니다.

지속 주문 검증은 전용 `titan_test` DB 환경에서 `./gradlew sustainedTradingTest --no-daemon`으로 별도 실행합니다. 8개 클라이언트가 큐 용량 2·100 각각에서 10초간 체결·취소·동일 요청 재전송을 반복하고 최종 잔고·원장·명령·Outbox를 대조합니다. 결과는 `build/reports/sustained-trading/queue-*.txt`에 저장됩니다. HTTP를 제외한 엔진·DB의 응답 대기형 부하이며 운영 처리량 목표를 뜻하지 않습니다. 테스트는 해당 전용 DB의 데이터를 초기화합니다.

새 DB로의 백업 복원은 `python3 dev/recovery/backup_restore.py`로 검증합니다. 도구가 만든 원본 DB를 백업하고 중지한 뒤 다른 DB에 복원하며 전체 테이블·시퀀스와 주문장 복구·잔여 체결을 확인합니다. [실행 안내](dev/recovery/README.md)에 범위와 결과 파일을 설명했습니다.

강제 종료 검증은 별도 자식 JVM을 커밋 직전·직후에 종료한 뒤 새 JVM에서 재요청과 체결을 확인합니다. [복구 검증 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/crash-recovery-guide.md)를 참고하세요.

알림 복구 검증은 수신 측 커밋 후 발송 JVM을 강제 종료합니다. 새 발송 JVM의 재전달 키·실행 UUID와 수신 측 업무 처리 1회를 확인합니다. [알림 중단·재전달 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/outbox-crash-recovery-guide.md)를 참고하세요.

DB 연결 중단 검증은 부분 체결·정산 SQL 실행 후 커밋 직전에 실제 거래 연결을 종료합니다. 롤백·엔진 차단·재시작·같은 요청의 중복 방지를 확인합니다. [DB 연결 장애 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/database-disconnect-guide.md)를 참고하세요.

커밋 성공 응답 유실 검증은 테스트용 PostgreSQL 중계기가 실제 COMMIT 완료 응답을 차단합니다. 새 JVM에서 저장된 체결·잔고를 중복 없이 복구하고 남은 주문도 체결합니다. [커밋 응답 유실 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/commit-reply-loss-guide.md)를 참고하세요.

DB 서버 자체의 중단·재시작은 `python3 dev/recovery/database_restart.py`로 별도 검증합니다. 일반 테스트와 분리된 서버 복구 테스트이며, 도구가 직접 만든 임시 DB만 종료합니다. [실행 안내](dev/recovery/README.md)를 참고하세요.

동시 주문 검증은 잔고 초과·동일 요청 재전송·다수 고객의 가격/접수 순번·취소와 체결 경합을 확인합니다. [동시 주문·취소 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/concurrent-trading-guide.md)를 참고하세요.

큐 포화·응답 지연·재전송을 실제 인증된 HTTP 요청으로 검증합니다. [처음 배우는 거래소 개발 학습 순서](https://github.com/kornpro/titan-exchange-docs/blob/main/learning/README.md)와 [첫 수업: 주문 응답과 재시도](https://github.com/kornpro/titan-exchange-docs/blob/main/learning/01-order-response-and-retry.md)를 함께 읽으세요.

운영 경보는 `OPERATIONAL_ALERTS_ENABLED=true`와 HTTPS `OPERATIONAL_ALERTS_URL`로 활성화합니다. 기본 비활성이며 별도 DB 경보 이력과 RestClient로 전달합니다. [경보 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/operational-alert-guide.md)를 먼저 확인하세요.

V12는 입출금 테이블 7개와 원장 유형을 추가하고 엔진·관리자 예약 대사를 주문+출금 합계로 확장합니다. 이 단계의 범위는 저장 기반이며 후속 구현은 아래 안내를 따릅니다. [저장 기반과 검증 범위](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-foundation-guide.md)를 참고하세요.

모의 입금은 내부 `ObserveDeposit` → `CreditDeposit` 명령으로 처리합니다. SYSTEM 주체, SIM 주소·규칙과 `TRANSFER_CLEARING_ACCOUNT_ID`가 필요합니다. [입금 코드와 테스트 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deposit-guide.md)를 참고하세요. 고객 입금 API·자동 수집기는 아직 없습니다.

모의 출금은 `RequestWithdrawal`, `CancelWithdrawal`, `AdminWithdrawalDecision` 내부 명령으로 신청·예약·승인·거절·취소합니다. V13에 관리자 변경 권한을 추가했습니다. [출금 코드와 검증 범위](https://github.com/kornpro/titan-exchange-docs/blob/main/development/withdrawal-request-guide.md)를 참고하세요. 후속으로 고객 API·승인 화면과 모의 지갑을 연결했으며 실제 외부 전송은 없습니다.

출금 고객 API와 `/admin/withdrawals` 화면을 연결했습니다. [권한·페이징·개발 실행 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/withdrawal-web-guide.md)를 참고하세요. 기존 인증 서버에는 출금 전용 scope 추가가 필요하며 실제 외부 전송은 없습니다.

모의 출금 전송·조회·확정 정산과 응답 유실 복구를 추가했습니다. 기본 비활성인 Java 모의 지갑이며 실제 코인은 전송하지 않습니다. [실행·복구 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/withdrawal-transfer-guide.md)를 참고하세요.

출금 상세에 전송·조회 시도 이력, UNKNOWN·소유권 만료 안내, 추적 UUID를 추가했습니다. [운영 화면 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/withdrawal-operations-guide.md)를 참고하세요.

출금 정체·소유권 복구 지연·반복 UNKNOWN 점검과 기존 경보 경로를 연결했습니다. [점검 기준과 운영 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/withdrawal-monitor-guide.md)를 참고하세요. 외부 발송은 기본 비활성입니다.

모의 입금 관찰값 수집·확인·잔고 반영과 고객/관리자 조회를 연결했습니다. 기본 비활성이며 실제 노드·HTTP 연결은 아닙니다. [입금 수집과 실습 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deposit-collection-guide.md)를 참고하세요.

입출금 한 건의 상태·원장·출금 예약 대사를 관리자 읽기 전용 화면에 추가했습니다. [비교 기준과 한계](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-reconciliation-guide.md)를 참고하세요.

기간별 입출금 점검 요청·재개·결과 저장과 50건 커서 조회를 추가했습니다. 작업자는 `TRANSFER_RECONCILIATION_ENABLED=true`로 켭니다. [일괄 점검 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-batch-guide.md)를 참고하세요.

입출금 일괄 점검의 불일치·검사 실패·진행 정체를 기존 운영 경보로 연결했습니다. [판단 기준과 운영 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-batch-alert-guide.md)를 참고하세요. 외부 발송은 기본 비활성입니다.

입출금 점검 결과별 확인 기록·조치 메모를 추가했습니다. 원래 결과를 변경하지 않고 관리자·요청 ID·추적 UUID를 별도 보존합니다. [사용 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-result-notes-guide.md)를 참고하세요.

입출금 점검 회차·결과·조치 메모의 대용량 조회 검증 도구를 추가했습니다. [측정 방법과 결과](https://github.com/kornpro/titan-exchange-docs/blob/main/development/transfer-history-performance-guide.md)를 참고하세요.

[HTTP 동시 거래 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/http-trading-load-guide.md)을 추가했습니다. 서명 JWT·실제 HTTP·거래 엔진·DB를 연결해 주문·취소·재요청과 최종 잔고·원장을 확인합니다. 전용 DB에서 `./gradlew httpTradingLoadTest --no-daemon`으로 실행합니다.

[고정 유입률 HTTP 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/fixed-rate-http-guide.md)을 추가했습니다. 예정 시간표에 따라 주문을 보내고 발생기 미전송·서버 큐 거절·최종 금융 정합성을 구분합니다. 전용 DB에서 `./gradlew fixedRateHttpTradingTest --no-daemon`으로 실행합니다.

[큐 포화 후 재시도·회복 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/http-retry-recovery-guide.md)을 추가했습니다. 같은 요청 번호의 복구와 완료 후 재전송이 추가 체결을 만들지 않는지 확인합니다.

[신규 주문·재시도 혼합 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/mixed-http-load-guide.md)을 추가했습니다. 신규 접수·재시도·결과 조회를 분리 집계하고 예정 시각부터 최종 결과까지의 지연과 금융 정합성을 확인합니다.

[지속 거래 JVM·큐 관측](https://github.com/kornpro/titan-exchange-docs/blob/main/development/soak-trading-guide.md)을 추가했습니다. 전용 DB에서 `./gradlew soakTradingTest -PsoakSeconds=120 --no-daemon`으로 실행하며 60~600초를 선택할 수 있습니다. 수동 GitHub 워크플로도 제공합니다.

10분 지속 관측과 2분 구간 비교를 완료했습니다. `dev/observability/summarize_soak.py`로 관측 CSV를 요약할 수 있습니다. 측정 결과와 해석 범위는 [지속 거래 관측 문서](https://github.com/kornpro/titan-exchange-docs/blob/main/development/soak-trading-guide.md)에 기록합니다.

[운영 배포 준비 점검](https://github.com/kornpro/titan-exchange-docs/blob/main/development/production-readiness-guide.md)을 정리했습니다. 외부 HTTPS 주소 검사를 공통 코드로 통일하고 잘못된 URI 오류에 입력 원문을 노출하지 않도록 했습니다. 실제 배포·외부 서비스 연결은 수행하지 않았습니다.

[거래 readiness·liveness](https://github.com/kornpro/titan-exchange-docs/blob/main/development/trading-readiness-guide.md)를 분리했습니다. 거래 준비 상태는 Spring 요청 수락·DB 정상·엔진 RUNNING을 함께 확인합니다.

[거래 엔진 종료 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/trading-shutdown-guide.md): 실행 중 커밋 대기, 대기·신규 요청 거절, 소유권 반환과 재시작 중복 방지를 확인합니다.

[실제 프로세스 정상 종료 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/process-shutdown-guide.md): SIGTERM·진행 중 HTTP 주문·소유권 반환·재시작 재요청을 연결해 확인합니다.

[HTTP 종료 대기 제한 초과](https://github.com/kornpro/titan-exchange-docs/blob/main/development/shutdown-timeout-guide.md): 제한 초과 후 커밋 완료와 커밋 전 강제 종료를 나눠 DB 결과·동일 키 복구를 검증합니다.

[엔진 20초 종료 대기 초과](https://github.com/kornpro/titan-exchange-docs/blob/main/development/engine-shutdown-timeout-guide.md): 실제 제한 초과 로그·프로세스 종료·미확정 정산 롤백·동일 키 복구를 검증합니다.

[배포·롤백 실행 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deployment-rollback-runbook.md)와 실행 기록 양식을 추가했습니다. `db/operations/deployment_status.sql`은 배포 전후 Flyway·엔진 상태·세션 락을 읽기 전용으로 관측합니다.

[격리 배포·이전 버전 복귀 리허설](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deployment-rehearsal-guide.md)을 추가했습니다. `python3 dev/recovery/deployment_rehearsal.py`로 동일 스키마의 두 JAR을 이전 → 현재 → 이전 순서로 실행하고 거래·재요청·잔고 보존을 확인합니다.

[스키마 변경 배포 기준](https://github.com/kornpro/titan-exchange-docs/blob/main/development/schema-compatibility-guide.md)을 추가했습니다. `python3 dev/recovery/migration_review.py --base <배포-커밋> --target HEAD`는 migration 변경을 분류하며 DB 호환성을 자동 승인하지 않습니다.

[테스트 확장 스키마 리허설](https://github.com/kornpro/titan-exchange-docs/blob/main/development/expanded-schema-rehearsal-guide.md): `deployment_rehearsal.py --expand-schema`는 새 임시 JAR에만 nullable 컬럼을 추가하고 이전 앱의 시작·거래·기존 값 보존을 검사합니다.

[스키마 호환성 부정 사례](https://github.com/kornpro/titan-exchange-docs/blob/main/development/incompatible-schema-guide.md): `deployment_rehearsal.py --incompatible-schema`는 readiness 성공 뒤 제약 위반·전체 금융 데이터 롤백·readiness 실패 전환을 검증합니다.

[배포 전 스키마 검증 묶음](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deployment-suite-guide.md): `python3 dev/recovery/deployment_suite.py`로 세 리허설을 순차 실행하고 시험 통과와 호환성 판단을 분리한 요약을 생성합니다.

[실제 환경 연결 계획](https://github.com/kornpro/titan-exchange-docs/blob/main/development/production-integration-plan.md)에 남은 작업의 우선순위·완료 조건과 스테이징 준비 양식을 정리했습니다. 스테이징 실행 전 설정 검사를 구현했습니다.

[스테이징 설정 검사 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/staging-settings-guide.md): `python3 dev/staging/check_settings.py`는 현재 환경 변수의 필수값·기능 조합을 검사합니다. 네트워크 요청은 하지 않으며 입력값을 출력하지 않습니다.

[격리 DB·HTTPS 연결 리허설](https://github.com/kornpro/titan-exchange-docs/blob/main/development/staging-connection-guide.md): `python3 dev/staging/connection_rehearsal.py`는 새 PostgreSQL과 실제 JAR에서 TLS·readiness·liveness·DB 중단 후 재시작을 확인합니다. 실제 외부 환경 연결은 별도입니다.

격리 연결 리허설은 잘못된 DB CA·호스트명에 대한 실제 JDBC 시작 거절도 검사합니다. 드라이버 TLS 원인과 비정상 종료를 확인한 뒤 정상 설정의 readiness 회복을 검증합니다.

[DB 역할 분리 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/database-role-guide.md): `python3 dev/staging/role_rehearsal.py`는 새 DB에서 migration 소유자와 앱 역할을 나누고 DML 허용·DDL 거절·실제 앱 시작을 확인합니다.

DB 역할 리허설은 migrator의 월별 파티션 생성과 분리 앱 계정의 실제 주문·부분 체결·취소·수수료·원장·재시작 재요청까지 검증합니다. 테스트 진입점을 통한 내부 엔진 호출이며 HTTP 고객 인증 검증은 별도입니다.

DB 역할 리허설은 이제 JDBC verify-full·앱 HTTPS·설정 검사를 결합합니다. 제한된 앱 계정의 실제 TLS 세션과 같은 구성의 거래·재시작을 확인합니다.

[JWT HTTPS 거래 통합](https://github.com/kornpro/titan-exchange-docs/blob/main/development/role-jwt-http-guide.md): 역할 리허설의 거래를 실제 인증된 HTTPS 주문·취소로 전환했습니다. 로컬 HTTPS JWKS 공개키 조회·8개 인증 거절·업무 데이터 불변·재시작 재요청을 확인합니다.

[JWT 키 교체·JWKS 장애](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-rotation-guide.md): 역할 리허설은 앱 재시작 없이 새 키 인증, 캐시된 키의 짧은 장애 대응, 새 키 조회 503에 따른 주문 거절·복구를 검증합니다.

[최초 JWKS 조회 장애·지연](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-cold-start-guide.md): 공개키 연결·응답 대기를 각각 3초로 제한하고, 빈 캐시에서 503·응답 보류·복구 및 거래 데이터 보존을 검증합니다.

[공개키 제거와 캐시](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-key-removal-guide.md): 서버에서 키를 제거한 직후의 캐시 인증과 재조회 이후 기존 토큰 거절·거래 데이터 보존을 검증합니다.

[공개키 캐시의 시간 만료 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-cache-expiry-guide.md): `python3 dev/staging/role_rehearsal.py --jwks-cache-expiry`로 실제 305초 대기 후 조회 장애·동일 토큰 복구·금융 데이터 보존을 확인합니다.

[공개키 조회 장애 로그](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-observability-guide.md): HTTP 오류·통신 오류를 구분하고 같은 요청 UUID 안에서 조회 실패와 401 응답의 순서를 검증합니다.

[공개키 로그의 Filebeat 수집·Kibana 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-kibana-guide.md): `python3 dev/observability/verify_jwks.py dev/runtime/staging/roles-검증ID`로 완료된 검증 로그를 수집하고 UUID·숫자 순서·최종 응답을 대조합니다.

[공개키 조회 실패 경보](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-guide.md): 60초 내 실패 3회 감지, JVM별 5분 생성 제한, 별도 스케줄러의 기존 경보 큐 저장·재시도와 한계를 설명합니다.

[공개키 장애 경보의 HTTPS 통합 검증](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-integration-guide.md): 실제 스케줄러의 DB 저장·시험 수신·추가 실패 억제·인증 복구를 확인합니다.

[경보 수신 실패 후 실제 재전송](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-retry-guide.md): `python3 dev/staging/role_rehearsal.py --jwks-alert-retry`로 첫 503 뒤 같은 본문·멱등 키와 새 실행 UUID를 확인합니다.

[경보 처리 후 응답 유실](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-response-loss-guide.md): `python3 dev/staging/role_rehearsal.py --jwks-alert-response-loss`로 결과 불명·동일 ID 재전송·시험 수신처의 단일 처리 기록을 검증합니다.

[수신처 재시작 후 멱등성](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-receiver-restart-guide.md): `python3 dev/staging/role_rehearsal.py --jwks-alert-receiver-restart`로 디스크 기록 직후 별도 JVM 종료·재시작·동일 경보 재수신을 검증합니다.

[같은 멱등 키의 본문 충돌](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-body-conflict-guide.md): 수신처 재시작 검증에서 다른 본문은 409로 거절하고 원래 본문은 204로 재수신하며 기존 처리 기록을 보존하는지 확인합니다.

[같은 멱등 키의 동시 요청](https://github.com/kornpro/titan-exchange-docs/blob/main/development/jwks-alert-concurrency-guide.md): 네 HTTP 요청을 함께 진행해 같은 본문 재수신과 다른 본문 충돌에서 키별 최초 저장이 한 번인지 확인합니다.

[DB 수신 기록과 업무 변경의 원자성](https://github.com/kornpro/titan-exchange-docs/blob/main/development/alert-inbox-transaction-guide.md): 유일 제약과 트랜잭션으로 동시 연결·중간 실패·롤백 후 재처리를 검증합니다.

[DB 커밋 뒤 수신처 종료·재전송](https://github.com/kornpro/titan-exchange-docs/blob/main/development/alert-db-receiver-restart-guide.md): `--jwks-alert-db-receiver`로 실제 HTTPS·별도 JVM·DB 멱등 처리를 연결해 검증합니다.

[고객 거래 화면](https://github.com/kornpro/titan-exchange-docs/blob/main/development/customer-trading-screen-guide.md): `/trade`에서 고객 로그인·호가/체결 자동 갱신·지정가 주문·취소·잔고·주문 내역을 사용합니다.

## Bitcoin Core regtest

실제 로컬 노드·지갑 RPC와 고객별 입금 주소 발급을 지원합니다. 자산 RBTC / 네트워크 BITCOIN_REGTEST를 사용하며 기본 비활성입니다. 실행 방법과 구현 경계는 [regtest 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/bitcoin-regtest-guide.md)를 참고하세요. 고객 페이지는 `/trade/bitcoin`입니다. regtest 입금 수집·확인·원장 반영은 별도 옵션으로 지원합니다. 실제 출금 전송은 후속입니다.

### On-Off Ramp 모의 금융 연결

고정 견적 → 공급자 예약 → 외부 자금 확인 → 교환 → 지급/환불 → 대사를 지원합니다. 기본 비활성화이며 실제 은행·운영 코인 연결이 아닙니다. [실행 안내](dev/ramp/README.md).


### VASP 모의 심사
`COMPLIANCE_ENABLED=true`로 신규 금융 접수의 신원/거래 승인을 확인합니다. 기본 false입니다. 관리자 화면은 `/admin/compliance`이며 다른 두 담당자가 자료 준비와 승인을 맡습니다. 상세 설명은 문서 저장소 `development/performance-ha/vasp-security.md`입니다. 실제 KYC/트래블룰 사업자 연결은 아닙니다.


### 출금 허용 주소와 OTP
고객 화면 `/trade/security`에서 OTP와 출금 주소를 관리합니다. 기본 비활성이며 [개발 실습](dev/withdrawal-security/README.md)의 설정 명령으로 다음 로컬 실행부터 켤 수 있습니다. 주소 등록 기본24시간 대기, 새 출금의 자산·네트워크·주소·메모 검사를 적용합니다. 주소 삭제는 기존 출금 취소가 아닙니다.


## 고객 데이터 분석 (선택 기능)
독립 Gradle 모듈 7개로 수집→Kafka→Streams→ClickHouse를 연결합니다.
[설치·실행·재사용 안내](dev/analytics/README.md).
기본 비활성이며 금융 원장의 기준은 기존 PostgreSQL입니다.

## 독립 Rust 분석 애플리케이션

[Ballista 기반 Rust 앱 실행·모듈 설명](applications/rust-analytics/README.md). 기존 Java 앱과 Kafka Streams 없이 별도 실행합니다.
