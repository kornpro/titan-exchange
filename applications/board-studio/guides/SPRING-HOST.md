# 내 Spring Boot 프로젝트에 게시판 옮기기

기존 사내 포털에 가입된 직원이 팀 게시판에 글을 쓰는 예제입니다. 포털은 그대로 로그인과 사용자를 관리합니다. 게시판은 사용자 이름으로 작성자를 기록하고, 지정하려는 운영자가 포털에 실제로 존재하는지만 확인합니다.

먼저 [실행 가능한 예제](../examples/spring-host/README.md)를 열어 작동을 확인하세요. 여기서는 그다음에 자기 프로젝트로 파일을 옮기는 순서를 설명합니다.

## 1. 서버 코드 옮기기

아래 Java 파일은 이름과 패키지를 그대로 복사하면 연결 작업이 적습니다. 원본은 `src/main/java/dev/boardstudio`에 있습니다.

| 가져올 파일 | 하는 일 |
|---|---|
| `AccountDirectory.java` | 사용자 이름이 실제 계정인지 묻는 인터페이스입니다. 내 프로젝트가 구현합니다. |
| `BoardModels.java` | 게시판 유형과 화면·서버 사이에 오가는 데이터를 정의합니다. |
| `BoardController.java` | 글·답글·관리자 기능을 API 주소에 연결합니다. |
| `BoardService.java` | 운영자 권한, 페이징, 답글 깊이, 고정·채택 규칙을 처리합니다. |
| `BoardMapper.java` | 애플리케이션이 호출하는 게시판 DB 조회·저장 메서드입니다. |
| `BoardApiErrors.java` | 게시판 API만 대상으로 오류를 읽을 수 있는 JSON으로 바꿉니다. |
| `package-info.java` | 패키지 전체의 역할을 설명합니다. |

Spring MVC, Spring Security, MyBatis, PostgreSQL JDBC, Flyway 의존성은 [예제 빌드 설정](../examples/spring-host/build.gradle)의 dependencies를 참고해 기존 프로젝트에 필요한 것만 추가합니다.

함께 복사할 SQL 조회 파일은 `src/main/resources/mappers/BoardMapper.xml`입니다. 패키지 이름을 변경하면 XML의 `namespace`와 `resultType`도 수정하세요. MyBatis가 파일을 읽도록 기존 설정에 해당 경로를 합칩니다. 이미 다른 매퍼가 있다면 기존 경로도 함께 유지합니다.

메인 클래스의 컴포넌트 탐색에 `dev.boardstudio`를 포함합니다. MyBatis의 `@MapperScan`으로 이 패키지도 찾아야 합니다. 메인 클래스가 이미 매퍼를 명시적으로 검색한다면 목록에 추가합니다. [포털 메인 클래스 예제](../examples/spring-host/src/main/java/dev/portalexample/PortalApplication.java)

로그인·가입·초기 관리자 전용인 `SecurityConfig.java`, `AccountController.java`, `StandaloneAccounts.java`, `BoardStudioApplication.java`, `WebPages.java`는 독립 앱에서 사용하는 파일입니다. 포털 예제에서는 자신의 로그인 설정과 HTML 경로를 담당하는 파일이 그 자리를 맡습니다.

## 2. 기존 사용자와 DB 연결하기

예제의 `PortalPeople`은 `AccountDirectory.exists(String username)`를 구현합니다. 자신의 서비스에서는 이미 쓰고 있는 사용자 저장소의 조회 함수로 바꿔도 됩니다.

```java
@Bean
AccountDirectory boardAccounts(UserRepository users) {
    return users::existsByUsername;
}
```

위 코드는 `UserRepository`에 `existsByUsername(String)`이 이미 있을 때의 예제입니다. 로그인할 때 Spring Security의 `Authentication.getName()`이 돌려주는 값과 조회에 쓸 값을 맞추세요. 이 예제에서는 둘 다 포털의 로그인 이름입니다. [포털 계정 연결 예제](../examples/spring-host/src/main/java/dev/portalexample/PortalPeople.java)

DB는 아래 순서로 맞춥니다.

1. [포털의 V2 게시판 SQL](../examples/spring-host/src/main/resources/db/migration/V2__portal_boards.sql)을 출발점으로 삼고, 자신의 Flyway 다음 번호를 사용합니다.
2. 운영자·작성자·답변 채택자의 외래 키 세 곳을 내 사용자 테이블의 키로 변경합니다. 예제는 `portal_people(login_name)`을 참조합니다. 이 키는 유일해야 합니다.
3. 계정 키가 숫자라면 인증 이름을 해당 계정의 고유 문자열 키에 매핑하는 설계나, 글·운영자·채택자 타입을 그 숫자 키에 맞추는 설계 중 하나를 정합니다. 예제는 문자열 로그인 키를 사용합니다.
4. 내 프로젝트에 `posts`, `boards` 등의 이름이 이미 있다면 테이블 이름을 정하고 마이그레이션과 Mapper XML 양쪽을 함께 수정합니다.

## 3. 기존 로그인에 붙이기

포털은 자신의 인증을 사용하며, 게시판 관리자 API는 Spring Security에서 `ROLE_ADMIN`을 요구합니다. 게시판별 읽기·쓰기 권한과 운영자 규칙은 `BoardService`가 확인합니다. 회사의 전체 관리자 권한 이름이 다르면 예제의 보안 설정과 `BoardService.operator`가 같은 역할을 보도록 맞춥니다.

React가 세션을 받으려면 `username`, `admin`, `csrfHeader`, `csrfToken` 네 값을 주면 됩니다. 예제에서는 포털의 `GET /portal/auth/session`이 이 값을 돌려줍니다. 로그인 요청은 일반 폼 `username`과 `password`를 보내며, 로그인·로그아웃 성공 후 화면이 세션을 다시 읽습니다. 별도 SSO 화면을 이미 사용한다면 `App.jsx`의 로그인 화면을 그 흐름에 연결하고, `api.js`의 세션 호출과 CSRF 처리를 기존 정책에 맞추세요. [포털 보안 예제](../examples/spring-host/src/main/java/dev/portalexample/PortalSecurity.java) · [세션 응답 예제](../examples/spring-host/src/main/java/dev/portalexample/PortalPages.java)

## 4. React 화면을 내 주소에 붙이기

`frontend/index.html`, `frontend/src/`, `frontend/package.json`, `frontend/package-lock.json`, `frontend/vite.config.js`를 복사합니다. 예제처럼 포털의 자산과 한 주소에서 제공하면 로그인 쿠키와 API를 같은 사이트에서 사용할 수 있습니다.

```sh
npm ci
VITE_AUTH_PATH=/portal/auth VITE_ALLOW_REGISTRATION=false npm run build -- --base=/community/
```

1. 만든 `dist`의 내용은 대상 프로젝트의 `src/main/resources/static/community/`에 넣습니다. 예제 Gradle 빌드는 실행 파일에 자동으로 포함합니다.
2. `/community/`, `/community/login`, `/community/admin`과 게시판 목록·상세 주소에서 `/community/index.html`을 서빙하도록 기존 컨트롤러에 추가합니다. 상세 페이지를 새로고침할 때도 React가 시작할 수 있습니다.
3. API 주소는 기본적으로 `/api/boards`, `/api/admin/boards`입니다. 다른 서비스와 겹치면 `BoardController.java`, `api.js`, 보안 경로 세 곳을 함께 수정합니다.

이 예제에서 React Router의 기본 주소와 Vite 자산 주소를 같은 /community/ 경로로 맞췄습니다. [React Router 기본 주소](https://reactrouter.com/api/declarative-routers/BrowserRouter) · [Vite 공개 주소](https://vite.dev/guide/build#public-base-path)

기존 React 앱에 일부 화면만 넣는 경우는 [재사용 안내](REUSE.md)의 두 번째 방법을 참고하세요.

## 5. 이식 후 직접 확인하기

- 기존 계정으로 로그인해 기존 프로필과 게시판 메뉴가 모두 열리는지 확인합니다.
- 관리자와 일반 회원이 같은 브라우저에서 세션을 공유하지 않도록 일반 창과 시크릿 창을 나눕니다.
- 관리자가 계층형 게시판을 만들고, 회원이 글을 등록하고, 관리자만 답글을 달도록 설정합니다.
- 회원 화면에서 답글을 펼친 뒤 글의 주소를 새로고침합니다.
- DB에는 기존 사용자 키가 작성자로 들어가고, 기존 게시판 앱과 별도 DB를 썼다면 양쪽 데이터가 각각 남습니다.
