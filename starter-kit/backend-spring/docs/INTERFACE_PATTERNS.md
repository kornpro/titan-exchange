# 인터페이스 프로젝트에서 가져온 설계와 적용 위치

고객 포털이 주문 결과를 저장하고, 보고서 화면에 보여 주고, Kafka로 배송 이벤트를 보내는 상황을 기준으로 읽으세요. 쓰기·조회 트랜잭션, 요청 추적, 작업 대기열, 중복 수신이 각각 판단하는 일이 있습니다.

## 조회 연결과 쓰기 연결

인터페이스 프로젝트의 `DataSourceConfiguration`은 HikariCP와 지연 연결 프록시를 쓰고, `BaseService`는 조회 메서드에 `@Transactional(readOnly = true)`를 붙입니다. 현재 그 프로젝트의 `RoutingDataSource`는 `master` 키를 반환하도록 구성되어 있습니다. 스타터는 같은 트랜잭션 표시를 활용해 실제로 읽기 풀을 선택하는 경로를 추가했습니다.

| 호출 | 선택 경로 |
| --- | --- |
| Flyway 마이그레이션 | 쓰기 풀 `writeDataSource` |
| `@Transactional` 쓰기 또는 강한 일관성을 원하는 조회 | 쓰기 풀 |
| `@Transactional(readOnly = true)`로 시작한 조회 | 읽기 풀이 켜져 있으면 `readDataSource`, 단일 DB 구성에서는 쓰기 풀의 읽기 전용 트랜잭션 |
| 이미 시작한 쓰기 트랜잭션이 조회 메서드를 호출 | 기존 쓰기 트랜잭션과 같은 연결 |
| 이미 시작한 읽기 전용 트랜잭션이 쓰기 메서드를 호출 | 트랜잭션 매니저가 거절 |

`DataSourceConfiguration`이 두 풀을 생성합니다. Spring의 `LazyConnectionDataSourceProxy`가 첫 SQL을 실행할 때 읽기 전용 상태에 맞는 풀을 고릅니다. `JpaPersistenceConfiguration`의 트랜잭션 매니저와 MyBatis는 같은 기본 DataSource를 사용합니다. MyBatis의 조회 경계는 `AbstractMyBatisDao`와 `WorkNoteDao`, JPA 커서 조회의 경계는 `ProjectRepository`에서 확인합니다. [Spring 지연 연결 및 읽기 전용 DataSource](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/jdbc/datasource/LazyConnectionDataSourceProxy.html)

새 프로젝트는 우선 단일 PostgreSQL로 실행합니다. 별도의 읽기 엔드포인트를 실제로 준비하면 `STARTER_READ_DB_ENABLED=true`, `STARTER_READ_DB_URL`, `STARTER_READ_DB_USERNAME`, `STARTER_READ_DB_PASSWORD`를 설정합니다. 읽기 계정에는 필요한 테이블의 SELECT 권한을 부여하고 TLS 설정을 적용합니다. 쓰기 직후 같은 데이터를 화면에 보여 줘야 하는 경우에는 쓰기 트랜잭션에서 응답 데이터를 읽거나 별도 조회를 쓰기 경로로 둡니다. 읽기 엔드포인트의 복제 지연과 장애 시 정책은 배포 구성에서 결정합니다.

`ReadRoutingTest`는 서로 다른 행을 가진 두 스키마로 실제 JPA와 MyBatis가 어디를 읽는지 확인합니다. `STARTER_TEST_READER_DB_URL`과 필요시 별도의 `STARTER_TEST_READER_DB_USERNAME`, `STARTER_TEST_READER_DB_PASSWORD`를 주면 별개 PostgreSQL 인스턴스에서도 같은 테스트를 수행합니다. 검증용 읽기 DB에 테스트 스키마를 생성할 권한이 필요합니다. 실제 읽기 전용 복제 서버에 테스트 DDL을 실행하지 마세요.

## 요청 ID와 외부 호출 기록

장애 문의에 요청 ID가 있으면 서버 로그에서 동일한 ID를 찾아 HTTP 응답과 외부 요청을 연결할 수 있습니다. 인터페이스 프로젝트의 Servlet MDC 필터·REST·Kafka 진단 패턴을 참고했습니다.

1. `RequestTraceFilter`가 `X-Request-ID`의 문자와 길이를 확인하거나 새 UUID를 발급합니다. 응답 헤더와 로그에 같은 ID를 기록합니다.
2. `PartnerRequestTrace`와 Kafka·RabbitMQ 발행기는 해당 ID를 전송 헤더에 붙입니다. HTTP 로그에는 호스트·메서드·상태·시간을 남깁니다.
3. 수신 측 작업을 구현할 때 메시지 헤더 값을 `RequestIds.open(candidate)`에 넘기고 `try-with-resources`로 로그 범위를 닫습니다. ID는 운영 추적용 값입니다.

## 제한된 백그라운드 작업

인터페이스 프로젝트의 `AsyncConfig`처럼 업무 작업에 별도 작업자와 대기열을 둡니다. `BoundedWorkConfiguration`의 `starterWorkExecutor`를 `@Qualifier("starterWorkExecutor")`로 주입하고 `execute` 또는 `CompletableFuture`에 넘깁니다. 기본 4개 작업자와 100개 대기열을 `STARTER_WORK_WORKERS`, `STARTER_WORK_QUEUE_CAPACITY`로 조절합니다. 요청 ID가 작업 스레드에도 유지됩니다. 대기열이 가득 찼을 때 컨트롤러에서 발생한 작업 거절은 503 JSON으로 반환됩니다. 잃어버리면 안 되는 업무는 DB나 브로커에 먼저 기록한 뒤 작업자가 실행하도록 구성합니다.

## 중복 메시지와 실패 후 재수신

인터페이스 프로젝트의 소비 완료 확인, 실패 이벤트, 복구 작업을 살펴보고 재수신 가능한 메시지의 공통 부분을 `ProcessedEventStore`에 두었습니다.

```java
@Transactional
public void applyOrderEvent(String eventId, OrderEvent event) {
    if (processedEvents.claim("order-projection", eventId)) {
        orders.apply(event);
    }
}
```

호출한 업무 서비스와 처리 키는 같은 PostgreSQL 트랜잭션에 있습니다. 같은 소비자·이벤트 키를 동시에 받으면 유일 제약으로 한 번만 등록됩니다. 업무 저장이 실패하면 처리 키도 롤백되어 다음 시도에서 처리할 수 있습니다. 브로커 확인은 이 서비스의 커밋 성공 뒤에 수행합니다. 확인을 보내기 전에 연결이 끊기면 재수신한 이벤트는 이미 처리한 키를 확인합니다. 대외 송신을 DB 커밋과 묶어야 한다면 별도 Outbox를 업무에 추가합니다.

## 검토한 코드의 적용 위치

| 인터페이스 프로젝트에서 읽은 부분 | 스타터 적용 |
| --- | --- |
| DataSource·기본 서비스·DAO·페이징 | 쓰기/읽기 풀·공통 CRUD·번호/커서 페이징 |
| MDC 필터·HTTP 진단·실행 시간 | 요청 ID와 HTTP 메타데이터·단조 시계 |
| AsyncConfig·배치 작업 | 제한된 작업 풀·요청 ID 복원·과부하 응답 |
| Kafka 발행·수신 확인·장애 이벤트 | 발행 결과 Future·추적 헤더·PostgreSQL 처리 키 |
| Redis 템플릿·유틸리티 | TTL이 명시적인 `RedisCache` |
| 날짜·변환·로그·외부 알림 유틸리티 | `common-core` 사용 예 및 선택형 연동 |
| 파트너별 콜백 매핑, 도메인별 암호·복구 규칙 | 신규 고객사의 계약별 어댑터 설계 참고 |
