# analytics-clickhouse

독립 Gradle 프로젝트입니다. 연결 공통 모듈에는 Titan 주문/잔고 규칙을 숨기지 않습니다.
[설치·실행·재사용 예제](../../dev/analytics/README.md)
[업무 예시·클래스 역할·장애 처리](../../titan-exchange-docs/learning/modules/analytics-libraries.md)

소스 루트에서 빌드: ./gradlew :analytics-clickhouse:build
로컬 Maven 발행: ./gradlew :analytics-clickhouse:publishToMavenLocal
필요한 의존 모듈도 함께 발행해야 합니다.
좌표: com.titanexchange.analytics:analytics-clickhouse:0.1.0-SNAPSHOT
