# 실행과 체험

고객 문의 게시판을 만드는 예제로 시작합니다. 관리자가 주소를 `support`로 저장하면 사용자 주소는 `/boards/support`가 됩니다. 글이 있는 상태에서 목록 옵션을 변경할 수 있습니다.

## 준비

Java 25, Node.js 22.12 이상, Docker Compose가 필요합니다. `java -version`으로 현재 터미널의 Java가 25인지 확인하세요. 여러 버전이 설치된 macOS에서는 `export JAVA_HOME="$(/usr/libexec/java_home -v 25)"`로 선택한 뒤 `export PATH="$JAVA_HOME/bin:$PATH"`를 실행합니다. 이 문서의 명령은 macOS/Linux 터미널 기준입니다. 프로젝트 최상위인 `applications/board-studio`에서 시작하세요.

```sh
export BOARD_DB_PASSWORD="$(openssl rand -hex 24)"
export BOARD_ADMIN_PASSWORD="$(openssl rand -hex 24)"
docker compose up -d
npm --prefix frontend ci
./gradlew bootRun
```

팁. 두 비밀번호는 다시 실행할 때도 같은 값을 사용하세요. 처음 시작하면 관리자 계정 `admin`을 DB에 생성합니다. 이미 있는 관리자 비밀번호는 환경 변수만 바꿔도 변경되지 않습니다. 생성한 비밀번호는 개인 비밀번호 관리자에 보관하세요. PostgreSQL 컨테이너가 준비 중일 때 부팅이 실패하면 `docker compose ps`로 상태를 확인한 뒤 다시 실행합니다.

별도 터미널에서 같은 프로젝트 폴더를 열고 다음을 실행합니다.

```sh
npm --prefix frontend run dev
```

브라우저에서 [http://localhost:5173](http://localhost:5173)을 엽니다. React 개발 서버가 API 요청을 Spring Boot로 전달합니다. Spring Boot 기본 포트는 18487이고 PostgreSQL 호스트 포트는 15484입니다.

## 처음 써보기

1. 로그인 화면에서 관리자 아이디 `admin`과 처음 설정한 비밀번호로 로그인합니다.
2. **게시판 관리 → 새 게시판**에서 이름 `고객 문의`, 주소 `support`, 유형 **계층형**을 선택합니다.
3. 읽기는 **누구나**, 쓰기는 **로그인 사용자**, 답글은 **운영자**로 둡니다.
4. 목록 표시 방식은 **페이지 번호**, 한 번에 표시할 글 수는 **2**로 저장합니다.
5. 게시판을 열어 원글을 세 개 써 보고 첫 글에 답글을 작성합니다.
6. 다른 브라우저 또는 시크릿 창에서 회원가입하면 일반 회원 권한으로 같은 화면을 체험합니다. 관리자 화면에서 그 회원 아이디를 운영자로 지정할 수도 있습니다. 여러 명은 쉼표로 구분합니다.
7. 관리 화면에서 목록 표시 방식을 **더 보기** 또는 **자동 스크롤**로 바꿉니다. 작성한 문의는 같은 주소에서 다시 조회됩니다. 자동 스크롤은 긴 목록에서 차이를 보기 쉬우며, 아래의 버튼으로 직접 불러올 수도 있습니다.

| 유형 | 시도할 동작 |
|---|---|
| 기본형 | 제목과 본문을 작성하고 검색합니다. |
| 단답형 | 관리자에서 최대 글자 수를 5로 지정하고 짧은 답을 남깁니다. |
| 계층형 | 원글 아래 답글을 펼치고, 답글 아래에 답글을 달아 봅니다. |
| 공지형 | 운영자로 작성한 뒤 상세 화면에서 공지 고정을 누릅니다. |
| 질문·답변형 | 두 계정으로 질문과 답변을 등록하고 질문 작성자가 답변을 채택합니다. |

## 한 파일로 묶어서 실행

```sh
npm --prefix frontend ci
./gradlew bootJar
java -jar build/libs/board-studio-0.1.0.jar
```

개발용 Spring 서버가 실행 중이면 먼저 종료합니다. 실행 중인 JAR를 같은 경로에서 다시 빌드하기 전에는 앱을 먼저 종료하세요. 계속 실행해야 한다면 빌드 결과를 다른 경로에 복사한 뒤 그 복사본을 실행합니다. 환경 변수와 DB는 계속 필요합니다. 브라우저에서 [http://127.0.0.1:18487](http://127.0.0.1:18487)을 엽니다. 이 방식에서는 Spring Boot가 React 화면과 API를 함께 제공합니다.

## 검증과 종료

시험 전용 DB에 접속한 서버에서 `node checks/smoke.mjs`를 실행하면 실제 API를 확인합니다. 실행한 셸에 `BOARD_ADMIN_PASSWORD`가 있어야 합니다. 검사마다 고유 주소의 시험 게시판과 회원을 작성하므로 별도 연습 DB를 사용하세요.

Spring과 React 개발 서버는 각각 터미널에서 Ctrl+C로 중지합니다. `docker compose stop`으로 DB를 중지할 수 있고, 다시 시작하면 기존 게시판이 남아 있습니다.
