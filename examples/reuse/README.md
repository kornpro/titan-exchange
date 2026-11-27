# 거래소 없이 공통 모듈 사용하기

이 폴더는 자체 settings.gradle을 가진 별도 Gradle 프로젝트입니다. 거래소 소스를 포함하지 않고 발행된 POM/JAR만 읽습니다.

## 가장 쉬운 확인

소스 저장소 루트에서 JDK 25와 Python 3를 준비하고 실행합니다.

```sh
python3 dev/verify_reuse.py
```

라이브러리 단위 검사 → 로컬 Maven 저장소 발행 → 이 예제를 저장소 밖 임시 폴더로 복사 → 9개 예제 실행 순서입니다. 결과는 `dev/runtime/full-audit/reuse`에 남고 임시 소비자 폴더는 제거합니다. 처음에는 Gradle/Maven 의존성을 받기 위한 인터넷이 필요합니다. Docker는 이 예제에 필요하지 않습니다.

## 필요한 것만 고르기

| 예제 | 의존 모듈 | 실제 확인 |
|---|---|---|
| core | foundation-core | 페이징 결과·재시도 간격, Spring/DB/Kafka 없는 클래스 경로 |
| json | foundation-json | 금액의 JSON 왕복 변환 |
| logging | foundation-logging | 부모/자식 UUID·비동기 종료 후 MDC 정리 |
| http | foundation-http | 로컬 HTTP 503 전파, POST가 몰래 재시도되지 않음 |
| servlet | foundation-servlet | 필터 설정 Bean 생성; 웹 서버 전체 실행은 아님 |
| redis | foundation-redis | API 컴파일·TTL 검증; 실제 Redis 통신은 아님 |
| kafka | foundation-kafka | MockProducer 발행 계약; 실제 브로커는 아님 |
| workers | foundation-workers | 반복 작업 시작·실행·종료 |
| ingestion | event-ingestion | 고정 시계와 메모리 발행기로 일반 쇼핑 이벤트 수집 |

실제 서버 통신 검사는 `dev/redis/verify.py`, `dev/kafka/verify.py`, `dev/analytics/verify.py`에서 별도로 수행합니다.

다른 프로젝트에서 JSON만 쓰려면 발행 저장소를 등록한 뒤 다음 의존성만 추가합니다.

```groovy
dependencies {
    implementation 'com.titanexchange:foundation-json:0.1.0-SNAPSHOT'
}
```

기존 다른 프로젝트에서는 그 프로젝트의 Gradle Wrapper를 그대로 사용합니다. 이 예제 폴더만 복사한다면 Gradle 9.1/JDK25 실행 환경을 준비하고 `-PlibraryRepository=/발행/저장소/경로`를 지정하세요.

이 작업은 저장소 내부 `build/reuse-repository`에 발행합니다. 인터넷 공용 저장소에는 업로드하지 않습니다. 팀 전체가 사용하려면 사내 Maven 저장소 주소·인증을 별도로 설정하세요. 최소 실행 코드는 각 예제의 `src/main/java/example/Example.java`에 있습니다.

## 사용 규칙

- 예제의 JDK는 25입니다. 라이브러리 소스는 release 21로 컴파일하지만 이번 실행 검증은 JDK 25에서 했습니다.
- 기존 클래스 이름을 유지하기 위해 여러 JAR가 common/logging 패키지를 나눠 갖습니다. 일반 classpath 사용이 기준이며 JPMS module-path 배포는 지원 검증하지 않았습니다.
- foundation-logging은 Logback 기반 순번 필터를 포함합니다. 다른 SLF4J 구현체를 함께 넣지 마세요.
- 라이브러리가 DB·Redis·Kafka 서버를 자동 생성하지 않습니다. 연결/종료·비밀 설정은 사용하는 앱이 소유합니다.
- 오류는 호출자에게 전달합니다. 재시도 여부와 중복 방지, 송금 결과 판단은 업무 코드의 책임입니다.
