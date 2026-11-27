# event-ingestion

독립 Gradle 프로젝트입니다. 연결 공통 모듈에는 Titan 주문/잔고 규칙을 숨기지 않습니다.
[설치·실행·재사용 예제](../../dev/analytics/README.md)
[업무 예시·클래스 역할·장애 처리](../../titan-exchange-docs/learning/modules/analytics-libraries.md)

소스 루트에서 빌드: ./gradlew :event-ingestion:build
로컬 Maven 발행: ./gradlew :event-ingestion:publishToMavenLocal
필요한 의존 모듈도 함께 발행해야 합니다.
좌표: com.titanexchange.analytics:event-ingestion:0.1.0-SNAPSHOT

Clock·발행기·비어 있지 않은 허용 종류 목록·양수 초당 한도가 필요합니다. 입력 목록을 전부 검증한 뒤 한도를 예약하고 발행합니다. 일부 발행 후 실패하면 같은 eventId로 재시도합니다. Clock.fixed와 메모리 발행기만 쓰는 [독립 최소 예제](../../examples/reuse/ingestion/src/main/java/example/Example.java)로 거래소 없이 실행할 수 있습니다.
