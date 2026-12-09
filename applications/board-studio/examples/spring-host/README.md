# Spring Boot 사내 포털에 게시판 붙이기

이 예제는 기존 직원 계정으로 팀 게시판을 쓰는 작은 Spring Boot 포털입니다. 포털은 자체 프로필과 로그인 주소를 가지고 있습니다. 기존 게시판 화면과 핵심 코드를 연결해, 직원은 포털 계정으로 글을 쓰고 관리자는 같은 로그인으로 게시판과 답글을 관리합니다.

- 포털 홈은 `/`입니다.
- 게시판 화면은 `/community/`입니다.
- 포털 로그인·세션은 `/portal/auth` 아래에 있습니다.
- 게시판 데이터 API는 `/api/boards`, 관리자 설정은 `/api/admin/boards`입니다.

이 저장소에서 예제를 빌드할 때는 Gradle이 상위 게시판 프로젝트에서 재사용할 Java 파일, SQL 조회 파일, React 화면만 가져옵니다. [다른 프로젝트로 손수 옮기는 안내](../../guides/SPRING-HOST.md)에는 복사 목록과 변경 예제가 있습니다.

## 실행하기

Java 25, Node.js 22.12 이상, Docker Compose가 필요합니다. 이 예제 폴더인 `applications/board-studio/examples/spring-host`에서 시작하세요. 아래 명령은 macOS/Linux 기준입니다.

```sh
export PORTAL_DB_PASSWORD="$(openssl rand -hex 24)"
export PORTAL_ADMIN_PASSWORD="$(openssl rand -hex 16)"
export PORTAL_MEMBER_PASSWORD="$(openssl rand -hex 16)"
docker compose up -d
npm --prefix ../../frontend ci
../../gradlew bootJar
java -jar build/libs/spring-host-0.1.0.jar
```

브라우저에서 [포털 홈](http://127.0.0.1:18489/)을 열고 **포털 계정 로그인**을 선택합니다. 회원 아이디는 `portal_member`, 관리자 아이디는 `portal_admin`입니다. 비밀번호는 각각 위에서 설정한 환경 변수 값입니다. 앱과 DB를 중지했다 시작할 때는 기존 값을 사용하세요. 계정 비밀번호는 최초 한 번 해시로 저장됩니다.

실행 중인 JAR를 같은 경로에서 다시 빌드하기 전에는 앱을 먼저 종료하세요. 계속 실행해야 한다면 빌드 결과를 다른 경로에 복사한 뒤 그 복사본을 실행합니다.

첫 접속에서 관리자 계정으로 팀 게시판을 하나 만듭니다. 별도의 시크릿 창에서 회원 계정으로 로그인해 글을 씁니다. 계층형으로 만들었으면 답글 권한을 **운영자**로 두고 관리자 창에서 답글을 작성할 수 있습니다. 포털 홈의 **내 포털 프로필**에서 같은 로그인 계정이 표시됩니다.

DB가 이미 있다면 Docker 대신 `PORTAL_DB_URL`, `PORTAL_DB_USER`, `PORTAL_DB_PASSWORD`에 **별도 예제 DB**를 지정할 수 있습니다. Flyway가 포털 계정과 게시판 테이블을 생성합니다. 이 예제는 정적 React 화면을 배포 파일에 포함하므로 `bootJar` 후 실행하는 방식이 가장 단순합니다.

시험 DB에서 `node checks/smoke.mjs`를 실행하면 로그인, 기존 직원 프로필, 관리자 권한, 운영자 아이디 조회, 글·답글, 상세 주소를 실제 서버에서 검사합니다. 매번 고유 주소로 시험 게시판 한 개를 만듭니다.

## 검증 범위

2026-12-09에 Java 25와 PostgreSQL 16.14로 실행했습니다. 포털 로그인·프로필, 관리자 설정, 일반 회원 문의, 관리자 답글, 상세 새로고침을 Chrome 및 HTTP에서 검증했습니다. 독립 게시판의 기존 HTTP 검사도 별도 시험 DB에서 통과했습니다. 예제 Compose는 PostgreSQL 18을 기본으로 제공하며, 이번 검증에는 설치되어 있던 PostgreSQL 16.14의 별도 DB를 사용했습니다.
