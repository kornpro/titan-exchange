# 독립 Spring Boot 백엔드 스타터

고객사 업무 API에 로그인, 목록, 보고서 조회, 파일 접수, 외부 연동이 필요할 때 이 폴더를 프로젝트 시작점으로 사용합니다. Java 25, Gradle Wrapper 9.1, Spring Boot 4.1.1, MyBatis 4.1.0을 사용합니다.

## 시작하기

Java 25와 Docker Compose 2.20 이상을 준비한 뒤 이 폴더에서 실행합니다. 처음 실행할 때 Gradle 배포 파일과 Maven 의존성을 받을 수 있어야 합니다.

```sh
cp .env.example .env
# .env에 STARTER_DB_PASSWORD와 로컬 로그인 값을 설정
set -a
. ./.env
set +a
docker compose up -d --wait postgres
./gradlew clean test :sample-app:bootJar
./run.sh
```

`local` 프로필은 127.0.0.1:18081에서 실제 PostgreSQL에 연결합니다. Flyway가 샘플 테이블을 만들며, 샘플 데이터는 Docker 볼륨에 보관됩니다. 로컬 계정이 필요하면 두 환경변수를 설정하세요. 실제 계정 연결은 `SampleAccounts`의 `UserDetailsService`를 교체하는 지점에서 시작합니다. 기본 프로필은 보안 세션 쿠키를 사용합니다. 로그인 세션은 서버의 `HttpSession`에 보관됩니다. JDBC URL·사용자·비밀번호는 새 프로젝트의 환경변수로 관리하세요.

실행 가능한 JAR은 `sample-app/build/libs/sample-app-0.1.0-SNAPSHOT.jar`에 생성됩니다.

## 브라우저 또는 HTTP 클라이언트에서 실습하기

1. `GET /api/auth/csrf`에서 받은 세션 쿠키, `data.headerName`, `data.token`을 보관합니다.
2. `POST /api/auth/login`에 쿠키와 CSRF 헤더를 붙이고 `application/x-www-form-urlencoded` 본문에 `username`, `password`를 넣습니다. 로그인 후 서버가 보낸 세션 쿠키를 사용합니다.
3. `GET /api/auth/me`로 로그인 상태를 확인합니다. 로그인 후 CSRF 토큰을 다시 받아 이후 쓰기 요청에 붙입니다.
4. 로그아웃할 때 같은 쿠키와 새 토큰으로 `POST /api/auth/logout`을 호출합니다.

쿠키를 보내는 브라우저 요청은 `credentials: "include"`를 사용합니다. CORS에는 실제 프론트엔드 출처를 정확히 넣습니다. 인증 실패는 401, 권한이나 CSRF 검증 실패는 403입니다. 허용되지 않은 브라우저 출처는 CORS 단계에서 거절됩니다.

서블릿 오류 경로에서도 HTTP 상태를 보존하고 공통 `ApiResponse`로 응답합니다. [실제 HTTP 검증과 오류 처리 복사 가이드](docs/ERROR_HANDLING.md)

| 요청 | 본문 또는 매개변수 |
| --- | --- |
| `POST /api/projects` | `{"name":"고객 포털"}` |
| `GET /api/projects` | `page=0&size=20` |
| `GET /api/projects/scroll` | 첫 요청은 `size=20`, 이후 `after=<nextCursor>&size=20` |
| `POST /api/work-notes` | `{"title":"메뉴 검토","status":"OPEN"}` |
| `GET /api/work-notes/search` | 선택 조건 `status=OPEN&limit=20` |
| `POST /api/work-notes/batch` | `{"notes":[{"title":"메뉴 검토","status":"OPEN"}]}` |
| `POST /api/uploads` | `multipart/form-data`의 `file` |
| `POST /api/uploads/thumbnail` | `multipart/form-data`의 `file`에 PNG/JPEG |

## 복사해서 시작하기

1. `backend-spring`을 통째로 복사하고 숨김 파일, `gradle/wrapper`, `gradlew`, `gradlew.bat`를 함께 가져갑니다. 빌드 결과와 로컬 설정은 새 저장소에서 생성합니다.
2. `settings.gradle`의 프로젝트 이름과 `build.gradle`의 그룹·버전을 변경합니다. Java 패키지를 바꿀 땐 Spring 스캔 범위, JPA 엔티티와 Repository, MyBatis의 XML 경로·namespace·타입 핸들러를 같이 변경합니다.
3. JPA와 MyBatis를 같은 트랜잭션에 넣을 때는 같은 DataSource와 트랜잭션 매니저를 사용합니다. JPA 변경을 같은 트랜잭션에서 SQL로 즉시 읽어야 할 때는 flush 시점을 지정합니다. 필요하면 선택형 읽기 풀을 추가할 수 있습니다.
4. 필요한 연동만 켭니다. 외부 호출에 쓰는 주소·권한·시간 제한과 결과가 불명확할 때의 재처리 방식을 업무 코드에서 정합니다.
5. 고객사 도메인에 맞춰 샘플 계정·테이블·API를 교체하고, 테스트와 Flyway 마이그레이션을 함께 갱신합니다.

[업무별 코드 복사와 실습 가이드](docs/USAGE_GUIDE.md) · [외부 연동별 설정·호출 예제](docs/INTEGRATIONS.md) · [읽기·쓰기 DB, 요청 추적과 중복 처리](docs/INTERFACE_PATTERNS.md) · [후속 백엔드 레퍼런스](docs/NEXT_REFERENCES.md)

상위 `starter-kit`에서는 같은 PostgreSQL 설정에 Redis를 함께 올릴 수 있습니다. 루트에서 `docker compose up -d --wait postgres redis`를 실행하세요. `STARTER_DB_PASSWORD`는 먼저 환경에 내보냅니다. 백엔드 자체 테스트는 PostgreSQL이 필요하고 Redis 테스트는 `STARTER_TEST_REDIS_PORT`를 지정할 때 실행됩니다.
