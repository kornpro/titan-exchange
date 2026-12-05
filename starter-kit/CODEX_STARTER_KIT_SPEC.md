# Codex Starter Kit & Reference Framework Specification v2.1

프리랜서 외주나 신규 프로젝트의 출발점으로 복사해서 사용할 네 개의 독립 프로젝트를 정의합니다. 각 프로젝트는 자체 빌드 설정, 환경변수 템플릿, 실행 방법과 README를 소유합니다. 상위 디렉터리와 형제 프로젝트의 파일은 빌드·실행 의존성에 포함하지 않습니다. 루트 Compose는 선택형 로컬 인프라입니다.

| 프로젝트 | 설계 범위 |
| --- | --- |
| `backend-spring` | Spring Boot API, JPA와 MyBatis 공존, 세션 인증, 공통 유틸리티, 외부 연동 |
| `frontend-vue` | Vue 3, Axios와 오류 정규화, 인증 라우팅, 재사용 UI와 폼·목록·상세 샘플 |
| `bigdata-java` | CSV·JSONL 생성, 청크 스트리밍, 가상 스레드·워커·파티션, 재시도·DLQ·지표 |
| `bigdata-rust` | generate·process·partition·benchmark CLI, 스트리밍, Rayon과 제한된 채널, 오류 격리 |

## Phase 1 구현 범위

- 루트에 PostgreSQL과 Redis용 선택형 Compose를 제공하고, `backend-spring`에 독립 Gradle Wrapper, 환경설정, 시작 스크립트와 README를 둡니다.
- `common-core`에 응답·오류·검증·페이징 DTO, JPA 시간 베이스와 독립 유틸리티를 둡니다. 각 유틸리티에 목적·의존성·사용 예시와 단위 테스트를 제공합니다.
- `persistence-jpa`에 Spring Data Repository와 페이지 변환을 두고, `persistence-mybatis`의 `BaseDao`·`AbstractMyBatisDao`는 명시적인 도메인 매퍼와 CRUD·카운트·페이지 처리를 공유합니다.
- `security-session`에서 세션과 BCrypt를 기본으로 사용하고, 로그인·로그아웃·현재 사용자·CSRF, JSON 401/403, 허용 출처 기반 CORS를 제공합니다.
- `sample-app`으로 JPA 프로젝트, MyBatis 작업 메모, 동적 조건·청크 삽입, 번호·커서 페이징과 실제 PostgreSQL의 읽기·쓰기 풀을 실습합니다. 추가 요청을 반영해 파일 업로드와 제한된 이미지 썸네일을 예제로 포함합니다.
- `integration-support`는 Redis·Kafka·RabbitMQ·SMTP·RestClient/웹훅·OAuth2 Client Credentials·S3·SQS·SNS·MongoDB·Elasticsearch·SFTP를 선택형 Bean으로 제공합니다.
- 인터페이스 프로젝트에서 발견한 범용 패턴을 요청 추적, 제한 작업 풀, 중복 메시지 저장 키 예제로 제공합니다.

## 후속 범위

Phase 2–5는 후속 작업입니다. [후속 백엔드 레퍼런스 우선순위](backend-spring/docs/NEXT_REFERENCES.md)를 참고하세요. Vue와 두 대용량 프로젝트 디렉터리는 예약 위치이며, Swagger를 포함한 후속 샘플 확장은 별도 단계에서 다룹니다.

각 기능은 명시적인 코드와 호출 예제를 우선합니다. 구현, 기본 환경에서의 테스트, 외부 서비스 연결 검증을 따로 기록합니다. [백엔드 실행·복사 안내](backend-spring/README.md)
