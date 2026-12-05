# 외부 연동을 복사해 쓰는 방법

쇼핑몰 예제에서 주문 결과를 캐시에 표시하고, 다른 시스템에 사건을 알리고, 영수증을 저장하는 상황을 떠올려 보세요. 설정값과 클라이언트 호출을 `integration-support`에서 맡고, 무엇을 언제 보내고 실패 시 어떻게 업무를 이어갈지는 애플리케이션 서비스가 결정합니다.

1. 필요한 Bean의 조건을 `.env.example`에서 켭니다. 예를 들어 `STARTER_INTEGRATIONS_REDIS_ENABLED=true`입니다.
2. Bean을 생성자로 주입합니다. 새 프로젝트가 필요한 어댑터 몇 개만 쓴다면 해당 클래스, 동반 Configuration 클래스, 대응 Gradle 의존성과 YAML만 가져옵니다.
3. 정상 처리와 실패를 서비스에서 구분합니다. DB 저장과 외부 발행을 함께 보장해야 하면 같은 DB 트랜잭션에 발행할 사건을 기록하고 별도 발행 작업자가 전송 상태를 관리합니다.

| 쓰임새 | Bean과 호출 | 외부에 준비할 것 |
| --- | --- | --- |
| 목록 캐시·TTL | `RedisCache.put(key, payload, Duration.ofMinutes(5))`, `get(key)`, `evict(key)` | Redis, 업무별 키 접두어, TLS와 인증이 필요한 경우 해당 설정 |
| 업무 이벤트 스트림 | `KafkaPublisher.publish(topic, orderId, json)` | 토픽·파티션, 브로커 주소, 운영 인증과 ACL |
| 비동기 작업 큐 | `RabbitPublisher.publish(exchange, routingKey, json)` | Exchange·Queue·Binding, 계정, DLQ 정책 |
| 이메일 | `SmtpNotifier.send(from, to, subject, body)` | SMTP 호스트, STARTTLS, 승인된 발신 주소 |
| 파트너 REST·웹훅 | `PartnerHttpClient.get("/v1/orders/42", Order.class)`, `post("/events", payload)` | HTTPS 출처, 계약에 따른 헤더·응답 DTO |
| 서버 간 OAuth2 | HTTP Bean에 `http.oauth-registration=partner` 지정 | client ID·secret, token URI, scope |
| 보고서·이미지 저장 | `S3Objects.upload(key, file, "application/pdf")`, `download(key)` | 버킷·리전, IAM과 수명주기 |
| 관리형 작업 큐 | `SqsQueue.send(json)`, `receive(10, 20)`, `acknowledge(receiptHandle)` | Standard Queue, visibility timeout·DLQ |
| 관리형 이벤트 분배 | `SnsPublisher.publish(json)` | Standard Topic ARN, 구독과 전달 권한 |
| 문서 저장·조회 | `MongoDocuments.save(document)`, `find(query, DocumentType.class, 50)` | MongoDB URI, DB 이름, `@Document` 매핑과 인덱스 |
| 검색·색인 | `SearchIndex.save(projection)`, `firstPage(query, Projection.class, 20)` | Elasticsearch HTTPS 주소 `host:port`, 인증, `@Document` 및 인덱스 매핑 |
| 파트너사 정산 파일 | `SftpFiles.upload(input, "out/report.csv")`, `download(path, output)` | 접속 계정, 개인키, 검증된 서버 키가 있는 `known_hosts` |

## 운영에 옮길 때 바꿀 위치

**캐시와 메시징.** Redis 장애가 나면 예외가 호출 서비스까지 전달됩니다. 원본 DB로 우회할 때는 허용량과 결과의 최신성 기준을 함께 정합니다. Kafka·RabbitMQ는 반환된 Future로 브로커 확인과 실패를 받습니다. RabbitMQ는 correlated confirm·publisher returns·mandatory 설정을 함께 복사합니다. 수신은 업무 서비스의 `@KafkaListener`나 `@RabbitListener`에서 payload 검증 → 업무 저장 → 프레임워크의 확인 단계로 연결합니다. 소비 그룹, 확인 방식, 재시도·DLQ는 처리의 중복과 순서 요구에 맞춰 결정합니다. SQS는 저장이 확정된 뒤 `acknowledge`를 호출합니다. 수신과 저장이 다시 실행될 수 있으므로 메시지에서 업무 키를 꺼내 중복을 막습니다. FIFO가 필요하면 SQS/SNS 요청에 group ID·deduplication ID 계약을 추가합니다.

**HTTP와 인증.** `RestClient`는 설정된 HTTPS 출처에만 요청하며 리디렉션을 따라가지 않습니다. 게이트웨이 타임아웃으로 전달 여부가 모호하면 동일한 업무 키로 조회하거나 수신 API의 멱등 키 규약을 적용합니다. OAuth2를 사용할 때는 Spring 등록 설정에서 `client_credentials`를 선택하고, 필요하면 등록별 scope를 붙입니다. 토큰은 서비스 등록 단위로 메모리에 캐시하며 만료 후 갱신합니다. 웹훅 서명이 필요한 프로젝트는 수신처의 서명·타임스탬프 계약에 맞춰 `CryptoUtils.hmacSha256`을 사용합니다.

**파일과 저장소.** AWS는 SDK의 기본 자격증명 체인을 사용합니다. 서비스 실행 역할에 버킷·큐·토픽별 최소 권한을 설정합니다. S3 다운로드는 `try (var stream = s3.download(key))`로 닫습니다. SFTP는 서버 키를 확인하고 같은 원격 디렉터리에서 임시 이름으로 쓴 뒤 최종 경로로 변경합니다. 상대 시스템의 rename·덮어쓰기 정책에 맞춰 파일명을 정합니다. 원격 파일 경로는 서비스가 관리합니다. MongoDB DSL의 필드와 조건은 업무 코드에서 구성합니다. 검색은 DB에서 만든 조회용 사본을 색인하고, 실패했을 때 재색인할 원본과 절차를 둡니다. 다량 검색은 Elasticsearch의 `search_after`와 PIT 적용을 검토합니다.

**SMTP.** 발송 함수의 성공은 SMTP 서버가 요청을 받았다는 범위입니다. 반송·수신 상태가 중요하면 메일 제공자의 이벤트를 받아 처리합니다. 샘플을 복사할 때 테스트 수신자와 실제 수신자를 구분하세요.

## 참고 문서

- Spring HTTP 클라이언트와 서버 대 서버 OAuth2 설정. [RestClient](https://docs.spring.io/spring-framework/reference/integration/rest-clients.html), [Spring Security OAuth2 Client](https://docs.spring.io/spring-security/reference/servlet/oauth2/client/authorized-clients.html)
- 브로커 응답 처리. [Spring Kafka 전송](https://docs.spring.io/spring-kafka/reference/kafka/sending-messages.html), [Spring AMQP 템플릿](https://docs.spring.io/spring-amqp/reference/amqp/template.html)
- 검색, 문서 저장소, 원격 파일. [Elasticsearch 클라이언트](https://docs.spring.io/spring-data/elasticsearch/reference/elasticsearch/clients.html), [MongoTemplate](https://docs.spring.io/spring-data/mongodb/reference/mongodb/template-api.html), [SFTP 세션](https://docs.spring.io/spring-integration/reference/sftp/session-factory.html)
- AWS SDK 예제. [S3](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/java_s3_code_examples.html), [SQS·SNS](https://docs.aws.amazon.com/sdk-for-java/latest/developer-guide/java_sqs_code_examples.html)
