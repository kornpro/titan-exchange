# API 오류 응답을 다른 Spring Boot 프로젝트에 적용하기

## 업무 예시

고객 포털에서 입력 검증에 실패하거나 서버가 요청을 처리하다가 오류를 반환하면, 프론트엔드는 HTTP 상태와 `error.code`를 보고 화면을 결정합니다. 서블릿이 404를 반환하면 HTTP 상태는 404이고, 응답 본문은 다음과 같습니다.

```json
{
  "success": false,
  "data": null,
  "error": {
    "code": "NOT_FOUND",
    "message": "Resource not found",
    "violations": []
  }
}
```

`ApiResponse`는 서버가 반환하는 공통 JSON 구조입니다. 오류 디스패치는 서블릿 컨테이너가 원래 요청의 오류를 처리하기 위해 내부에서 오류 경로를 호출하는 동작입니다. Spring Boot는 기본 오류 경로로 `/error`를 사용합니다. [Spring Boot 오류 처리](https://docs.spring.io/spring-boot/reference/web/servlet.html#error-handling)

## 실제 처리 순서

| 오류가 발생한 곳 | 처리 코드 | 반환 내용 |
| --- | --- | --- |
| 입력 검증·업무·MVC 예외 | `GlobalExceptionHandler` | HTTP 상태와 `ApiResponse.failure`. 요청 본문의 `@Valid` 오류는 `violations`에 필드 정보를 포함합니다. |
| 인증·권한·CSRF 검사 | `SessionSecurityConfiguration` | 401 `UNAUTHORIZED` 또는 403 `FORBIDDEN` |
| 컨테이너가 오류 경로로 전달 | `ApiErrorController` | 원래 HTTP 상태와 `ErrorCode.fromHttpStatus`로 고른 오류 코드. 개별 매핑이 없는 4xx·5xx는 각각 `HTTP_ERROR`·`INTERNAL_ERROR`를 사용합니다. |

오류 디스패치에서는 서블릿의 상태 속성을 읽습니다. 응답은 항상 JSON으로 내려가며, 메시지는 `ErrorCode`에 선언한 공개 문구를 사용합니다. 원래 예외 메시지와 스택 트레이스는 서버 로그에서 확인합니다.

## 복사 순서

1. Spring Boot 4 MVC 프로젝트의 컴포넌트 스캔 범위에 `ApiErrorController`와 공통 `ApiResponse`, `ErrorCode`, `BusinessException`, `GlobalExceptionHandler`를 가져옵니다. 공통 모듈을 복사했다면 샘플 앱과 같은 방식으로 의존성을 연결합니다.
2. Spring Security를 쓰는 경우 `SessionSecurityConfiguration`의 `errorDispatch` 매처를 기존 인증 규칙 앞에 둡니다. 서블릿 `ERROR` 디스패치와 오류 경로가 모두 맞을 때 통과합니다. 브라우저가 오류 경로를 직접 요청할 때는 기존 접근 규칙이 적용됩니다.
3. 오류 경로를 바꾸면 `spring.web.error.path`에 값을 지정합니다. 컨트롤러 매핑과 Security 매처는 이 설정을 함께 읽습니다.
4. 회사별 업무 오류 코드를 `ErrorCode`에 추가합니다. 예를 들어 주문 상태 변경 충돌은 업무 코드로 구분하고, HTTP 409는 유지할 수 있습니다. 프론트엔드 분기는 공개 메시지 문자열 대신 `error.code`를 기준으로 작성합니다.

## 실제 서버에서 검증하기

`backend-spring`에서 `.env.example`을 복사하고 로컬 PostgreSQL 암호를 설정한 뒤 실행합니다.

```sh
set -a
. ./.env
set +a
docker compose up -d --wait postgres
./gradlew :sample-app:test --tests dev.starterkit.ApiErrorHttpTest
```

테스트는 임의 포트에서 내장 Tomcat을 실행합니다. 테스트용 필터가 `sendError(404)`를 호출하거나 서블릿 예외를 던지면 Tomcat이 실제로 오류를 디스패치합니다. HTTP 클라이언트로 상태, JSON의 오류 코드, 캐시 정책과 세부 메시지 비노출을 확인합니다. 대상 프로젝트에서 재사용할 때에는 테스트용 필터를 `src/test`에 둡니다. 프록시·게이트웨이가 자체 생성한 응답과 브라우저 연결 오류는 프론트엔드 클라이언트에서 별도로 처리합니다.
