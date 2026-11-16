# 분석 기능 실행하기

거래 앱만 켠다고 분석 작업자가 자동 실행되지는 않습니다.
먼저 Titan 없이 구매 예제로 확인한 뒤 확정 업무 Outbox를 연결하세요.

## 1. 준비
JDK 25와 Docker Desktop을 준비합니다. 공통 JAR는 Java 21 대상으로 컴파일하지만 저장소 빌드는 JDK 25입니다.
ANALYTICS_PASSWORD에 로컬 ClickHouse 비밀번호를 설정합니다. 비밀값 파일은 Git에서 제외되는 dev/runtime/ 아래만 사용하세요.
다른 서버의 비밀번호나 지갑 키를 예제 값으로 쓰지 마세요.

소스 저장소 루트에서 ./dev/analytics/start.sh를 실행합니다.
기존 개발 Kafka와 별도 ClickHouse(127.0.0.1:18123)를 준비합니다.
events/metrics/rejected 분석 토픽은 각각 3파티션, 보관 기간은 7일입니다. 기존 주문 결과 토픽은 변경하지 않습니다.
ClickHouse는 25.8 LTS 이미지 계열입니다. Kafka Java 라이브러리는 Gradle 잠금파일을 따릅니다.

## 2. 세 터미널에서 실행
모든 터미널에 동일한 JAVA_HOME, ANALYTICS_PASSWORD를 설정합니다.
ANALYTICS_PREFIX 기본값은 titan-analytics-v1입니다. 다른 값을 사용하려면 해당 분석 토픽 3개를 먼저 생성하세요.

터미널 A: mkdir -p dev/runtime/analytics-logs
그 다음:
modules/analytics-example/build/install/analytics-example/bin/analytics-example streams > dev/runtime/analytics-logs/streams.json 2>&1

터미널 B:
modules/analytics-example/build/install/analytics-example/bin/analytics-example sink > dev/runtime/analytics-logs/sink.json 2>&1

터미널 C:
modules/analytics-example/build/install/analytics-example/bin/analytics-example send
modules/analytics-example/build/install/analytics-example/bin/analytics-example report

send는 같은 PURCHASE를 두 번 보냅니다. 몇 초 뒤 건수 1, 금액 10000, 단위 KRW가 보여야 합니다.
send를 다시 실행하면 새 사건이므로 건수 2가 됩니다.
streams/sink는 Ctrl+C로 종료합니다. 재시작할 때 같은 prefix와 상태 폴더를 유지하세요.
ANALYTICS_STATE는 Streams 상태 폴더입니다. 여러 프로세스가 같은 폴더를 동시에 사용하면 안 됩니다.

## 3. Titan 연결
환경변수:
- ANALYTICS_ENABLED=true
- ANALYTICS_KAFKA=127.0.0.1:19092
- ANALYTICS_PREFIX=titan-analytics-v1
- ANALYTICS_SUBJECT_KEY: 별도로 생성한 32자 이상의 분석 전용 비밀 키
- ANALYTICS_CLICKHOUSE=http://127.0.0.1:18123
- ANALYTICS_USER=analytics
- ANALYTICS_PASSWORD: 앞에서 정한 로컬 저장소 비밀번호

고객 가명 키를 임의로 바꾸면 과거와 현재 고객 식별자가 달라집니다. 분석 버전/보관 정책과 함께 교체하세요.
앱을 정상 종료한 뒤 빌드하고 다시 실행합니다. 실행 중인 bootJar를 덮어쓰지 마세요.
Flyway V45는 Outbox/트리거를 준비하지만 업무 수집은 기본 꺼짐입니다.
DB 관리 도구(IntelliJ Database 콘솔/psql)에서 dev/analytics/capture-on.sql을 실행하면 이후 업무를 수집합니다.
과거 거래를 자동으로 전체 복사하지 않습니다.
관리자 로그인 후 https://localhost:18443/admin/analytics에서 확인합니다. ORDER_READ 권한이 필요합니다.
고객 로그인 후 /trade, /trade/transfers, /trade/security 화면 조회를 수집합니다.
POST /trade/api/analytics/events는 고객 세션과 CSRF 토큰이 필요합니다.
분석 조회가 503이면 비어 있는 통계가 아니라 연결 실패입니다.

## 4. 종료·장애
- 수집만 중지: capture-off.sql. 이미 쌓인 편지는 계속 발송할 수 있습니다.
- 앱 연결 비활성: ANALYTICS_ENABLED=false로 앱 재시작. DB 수집 스위치도 반드시 확인하세요.
- 저장소만 중지: docker compose -f dev/analytics/compose.yml stop
- 데이터 보존하며 구성 종료: docker compose -f dev/analytics/compose.yml down
- 볼륨 삭제 옵션은 사용하지 마세요. 분석 이력이 삭제됩니다.
- 분석 기능만 종료하면서 기존 공용 Kafka까지 내리지 마세요.
- Sink 실패: 연결을 복구하고 sink를 다시 실행합니다. 미확정 위치부터 읽습니다.
- rejected 토픽 사유: INVALID_EVENT, INVALID_KEY, EVENT_ID_CONFLICT, LATE_OR_FUTURE_EVENT.

## 5. 다른 프로젝트에서 재사용
소스 루트에서:
./gradlew :event-core:publishToMavenLocal :event-ingestion:publishToMavenLocal

새 Gradle 프로젝트:
repositories { mavenLocal(); mavenCentral() }
dependencies {
    implementation 'com.titanexchange.analytics:event-ingestion:0.1.0-SNAPSHOT'
}

수집만 쓰면 Kafka Streams/ClickHouse는 따라오지 않습니다.
Kafka 발행은 event-kafka, 계산은 event-streams, 저장은 analytics-clickhouse를 추가합니다.
사용할 의존 모듈도 함께 Maven에 발행해야 합니다. 사내 Maven 저장소로 옮겨 배포할 수도 있습니다.
공개 Maven Central이나 사내 원격 Maven 배포는 수행하지 않습니다.
최소 사용 예제는 modules/analytics-example이며 Titan 애플리케이션/DB 없이 실행됩니다.
자동 설정 starter가 아니라 생성자에서 연결 설정과 EventPublisher를 명시적으로 전달하는 라이브러리입니다.

## 6. 자동 검증
python3 dev/analytics/verify.py

이 실행 전용 DB/Kafka/ClickHouse를 만들고 종료 시 도구가 만든 컨테이너만 제거합니다.
기존 로컬 거래 DB를 삭제하지 않습니다. 결과는 dev/runtime/analytics-verification/에 저장됩니다.
실행 스크립트의 초당 한도/메모리/보관 기간은 초기값이며 운영 처리량을 보장하지 않습니다.


## 분석 작업자 로그와 독립 사용 확인
분석 실행 로그는 dev/runtime/analytics-logs/*.json으로 보냅니다.
Filebeat가 JSON의 MDC를 uuid/root_uuid/parent_uuid/sequence로 옮긴 뒤 기존 Logstash로 전달합니다.
처음에는 ./dev/observability/start.sh로 갱신된 폴더 연결을 적용하세요.
Kibana에서 uuid를 검색하고 sequence 오름차순으로 확인합니다.
간단한 로그 확인: analytics-example 실행 인수 trace를 사용합니다. 실제 작업은 streams/sink입니다.

독립 프로젝트 예제:
./gradlew :event-core:publishToMavenLocal :event-ingestion:publishToMavenLocal
./gradlew -p dev/analytics/reuse-example run
이 예제는 rootProject를 참조하지 않고 Maven 좌표만 사용합니다.

다중 모듈에서 특정 Titan 테스트만 실행할 때는 :test --tests 패턴을 사용합니다.
test --tests 패턴은 모든 하위 모듈에 같은 이름을 찾으므로 다른 모듈에서 일치하는 테스트가 없을 수 있습니다.
