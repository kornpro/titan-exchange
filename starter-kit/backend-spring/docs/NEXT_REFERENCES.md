# 다음에 추가할 백엔드 레퍼런스

아래 표는 후속 구현 우선순위입니다. 견적 요청 접수 예제에 순서대로 적용하면 로그인·권한·등록·발행·운영 확인을 한 흐름으로 실습할 수 있습니다.

| 우선순위 | 추가할 레퍼런스 | 바로 활용할 수 있는 부분 |
| --- | --- | --- |
| 1 | **OpenAPI 계약과 Vue 연동 예제** | 현재 `ApiResponse`, 오류 코드, 로그인·CSRF, 페이징을 명세에 담고, TypeScript 요청·응답 타입을 생성합니다. 백엔드 변경으로 프론트엔드 계약이 깨지는지도 CI에서 검사합니다. [OpenAPI 명세](https://spec.openapis.org/oas/v3.1.0.html) · [TypeScript Axios 생성기](https://openapi-generator.tech/docs/generators/typescript-axios/) |
| 2 | **회사별 데이터 접근 권한과 변경 이력** | 같은 `USER` 권한이어도 A사 사용자가 B사 프로젝트를 조회하거나 수정할 수 없는 예제입니다. 목록·상세·수정·파일 다운로드에 같은 소유권 규칙을 적용하고, 관리자 변경은 누가 언제 무엇을 바꿨는지 남깁니다. [Spring Security 메서드 권한 검사](https://docs.spring.io/spring-security/reference/servlet/authorization/method-security.html) |
| 3 | **중복 등록 방지와 알림 재전송** | 지금의 중복 처리 키는 **수신 메시지**에 적용됩니다. 여기에 등록 API용 `Idempotency-Key`와 Outbox를 추가하면, 등록 버튼을 두 번 눌러도 한 건만 생성하고, 저장 직후 알림 발행에 실패해도 나중에 다시 보낼 수 있습니다. [Stripe 중복 요청 처리](https://docs.stripe.com/api/idempotent_requests) · [Spring Modulith 이벤트 발행 기록](https://docs.spring.io/spring-modulith/reference/events.html) |
| 4 | **실제 서비스 통합 테스트와 운영 점검** | PostgreSQL·Redis에 이어 Kafka·RabbitMQ도 컨테이너로 띄워 발행 실패, 수신 재시도, 중복 수신을 재현합니다. Actuator로 서비스 상태를 확인하고, 기존 요청 ID로 장애 로그를 찾는 절차까지 남깁니다. [Spring Boot Testcontainers](https://docs.spring.io/spring-boot/reference/testing/testcontainers.html) · [Actuator 상태 점검](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html) |
