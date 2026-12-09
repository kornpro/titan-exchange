# 처음 읽는 React와 게시판 코드

## 1. 고객 문의 한 건을 따라가기

관리자가 고객 문의 게시판을 만들고 주소를 support로 지정합니다. 게시판 설정 한 줄이 DB에 저장됩니다. 사용자는 그 주소에서 문의를 쓰고 운영자는 그 문의에 답글을 답니다. 목록을 2건씩 표시할 때 문의 두 개가 한 묶음에 들어갑니다. 한 문의에 답글이 5개 달려도 목록에서는 문의 한 건입니다.

## 2. 먼저 알아둘 용어

| 용어 | 이 프로젝트에서의 뜻 |
|---|---|
| 컴포넌트 | 화면 한 부분을 그리는 함수. PostForm은 글쓰기 폼입니다. |
| JSX | JavaScript에서 HTML과 비슷하게 화면을 표현하는 문법. {board.name}은 게시판 이름을 삽입합니다. |
| props | 부모 화면이 자식에게 건네는 값. PostForm에는 게시판 설정과 세션을 넘깁니다. |
| state | 바뀌면 화면이 다시 그려지는 값. useState로 제목을 보관하고 setTitle로 고칩니다. |
| effect | 화면이 그려진 뒤 외부 작업을 실행하는 부분. 목록 요청과 스크롤 감시가 대표적입니다. |
| ref | 화면을 다시 그리지 않고 기억하는 값 또는 HTML 요소. 자동 스크롤 감시 대상과 진행 중인 요청을 기억합니다. |
| API | 화면이 서버에 데이터를 요청하는 주소와 규칙. 예를 들어 GET /api/boards/support/posts입니다. |
| 세션·CSRF 토큰 | 세션 쿠키는 로그인한 사용자를 식별합니다. CSRF 토큰은 저장·삭제처럼 상태를 바꾸는 요청에 함께 보내는 값입니다. |
| 커서 | 다음 글 묶음의 기준. 마지막으로 표시한 글 ID를 보내면 서버가 그 글의 작성 시각과 ID를 조회합니다. |
| 마이그레이션 | DB 구조를 바꾸는 버전별 SQL. Flyway가 적용 이력을 관리합니다. |

## 3. 버튼을 누르면 일어나는 일

**게시판 저장.** BoardAdmin의 BoardForm이 입력을 모아 api.saveBoard를 호출합니다. SecurityConfig가 관리자 권한을 확인하고 BoardController가 설정을 받습니다. BoardService.saveBoard가 이름, 주소, 숫자 범위, 권한, 운영자 계정을 확인합니다. 주소 유일 제약으로 같은 주소를 동시에 생성해도 한 건만 성공합니다. 글이 있는 게시판의 유형은 바꿀 수 없고 생성된 주소는 고정입니다. 저장 응답을 받으면 관리자 목록을 다시 읽습니다.

**글 목록 조회.** BoardList가 게시판 설정을 먼저 읽습니다. 페이지 번호는 page를, 더 보기와 자동 스크롤은 after를 보냅니다. 검색어 q는 URL에 남습니다. BoardService.posts는 고정 공지와 일반 원글을 따로 읽습니다. 번호 방식은 같은 검색 조건으로 개수를 셉니다. 커서 방식은 요청 크기보다 한 건 더 읽어 다음 묶음이 있는지 확인합니다. 더 보기와 자동 스크롤은 같은 로딩 함수를 사용하며, 요청이 진행 중이면 다음 요청을 기다립니다.

**글 상세와 답글.** PostDetail에서 답글을 펼치면 ReplyList가 해당 부모의 직계 답글을 10개씩 불러옵니다. 계층형은 그 아래에 같은 컴포넌트를 다시 사용합니다. 상세로 이동할 때 직전 목록과 스크롤 위치를 탭 메모리에 저장합니다. 같은 목록으로 돌아오면 복원하고, 글이 바뀌었으면 다시 조회합니다.

**로그인과 실패 처리.** 첫 화면에서 App이 GET /api/session을 호출합니다. 로그인이나 로그아웃 뒤에는 세션 정보를 갱신합니다. 저장할 때 서버가 읽기·쓰기·답글 권한을 다시 확인합니다. 입력 검증 실패에서는 폼 값을 유지하고 메시지를 표시합니다. 자동 스크롤이 실패하면 더 보기 버튼으로 재시도합니다.

## 4. React 코드 지도

| 파일 | 역할과 수정 위치 |
|---|---|
| frontend/index.html | HTML 시작점. root 영역과 문서 제목을 정의합니다. |
| frontend/src/main.jsx | createRoot로 React를 HTML에 붙입니다. BrowserRouter가 주소와 화면을 연결합니다. |
| frontend/src/App.jsx | App은 세션과 메뉴, 경로를 관리합니다. Home은 게시판 목록, Login은 로그인과 가입을 맡습니다. |
| frontend/src/BoardAdmin.jsx | BoardAdmin은 관리 목록과 현재 편집 대상을 선택합니다. BoardForm.change는 값을 갱신하고 submit은 저장합니다. Select는 설정 화면에서 공통으로 쓰는 선택 목록입니다. |
| frontend/src/boardOptions.js | 코드와 한글 이름, 새 게시판 기본값을 모읍니다. 기본 페이지 크기는 defaultBoardSettings.pageSize입니다. |
| frontend/src/BoardList.jsx | BoardList가 설정을 읽고 BoardPosts가 검색과 페이징을 맡습니다. pageLink는 검색어가 포함된 링크, rememberList는 직전 위치, more는 다음 묶음 로딩을 담당합니다. |
| frontend/src/PostForm.jsx | 글쓰기·수정·답글 입력 폼을 공유합니다. 단답형과 답글에서 어떤 필드를 보여줄지도 여기서 정합니다. |
| frontend/src/PostDetail.jsx | PostDetail은 글과 게시판을 읽습니다. PostNode는 글 한 개와 가능한 작업을 보여주고 act는 작업 실패를 처리합니다. ReplyList는 답글을 불러옵니다. |
| frontend/src/api.js | request가 HTTP, JSON, CSRF를 공통 처리합니다. api는 각 화면에서 사용하는 주소와 메서드를 모읍니다. |
| frontend/src/useLoad.js | 읽는 중·성공·실패를 같은 형태로 돌려주고 화면이 바뀐 뒤 도착한 응답을 버립니다. |
| frontend/src/styles.css | 입력칸, 버튼, 목록, 모바일 배치를 모읍니다. :root의 --accent가 주요 색입니다. |

예를 들어 글 제목의 value는 현재 state를 표시합니다. 입력하면 onChange에서 setTitle(event.target.value)를 호출하고 React가 화면을 갱신합니다. 폼을 읽을 때는 입력칸 → state → submit → API 순으로 따라가면 됩니다.

## 5. 서버와 DB 코드 지도

Java 파일은 src/main/java/dev/boardstudio에 있습니다. SQL과 설정은 src/main/resources에 있습니다.

| 파일 | 역할과 수정 위치 |
|---|---|
| BoardStudioApplication.java | Spring Boot 실행 시작점입니다. |
| BoardModels.java | 유형, 권한, 설정, DB 조회 결과, 화면 응답을 정의합니다. PostView.of는 글 ID를 문자열로 보내고 삭제 글 원문을 숨깁니다. |
| BoardController.java | HTTP 주소와 메서드를 서비스에 연결합니다. 목록·상세, 설정, 편집·삭제·고정·채택을 받습니다. |
| BoardService.java | saveBoard는 설정 검증, posts는 페이징, create는 글 생성·깊이 검사, readable은 접근 검사, accept는 질문·답변 관계 검사를 맡습니다. |
| BoardMapper.java | 서비스에서 부르는 DB 메서드 목록입니다. 같은 이름을 XML에서 찾을 수 있습니다. |
| mappers/BoardMapper.xml | 실제 SQL입니다. rootFilter를 개수와 본문 조회가 공유합니다. roots는 원글, replies는 직계 답글, pinned는 고정 공지를 읽습니다. |
| AccountDirectory.java | 운영자 아이디가 있는지 앱의 사용자 저장소에서 확인하는 인터페이스입니다. |
| StandaloneAccounts.java | 독립 앱의 계정 조회·저장과 운영자 아이디 확인을 담당하는 MyBatis 매퍼입니다. |
| BoardApiErrors.java | 게시판 API에서 발생한 업무 오류를 화면이 읽을 수 있는 메시지로 바꿉니다. |
| SecurityConfig.java | 로그인, 관리자 경로, 비밀번호 해시, 초기 관리자 등록을 구성합니다. |
| AccountController.java | 회원가입과 세션 API입니다. 가입 시 일반 회원을 만들고 BCrypt 입력 범위를 검사합니다. |
| WebPages.java | 독립 앱에서 React 주소를 열 때 index.html을 전달합니다. |
| package-info.java | Java 패키지와 구성 요소의 책임을 요약합니다. |
| db/migration/V1__board_studio.sql | 계정, 게시판, 운영자, 글, 채택과 제약을 생성합니다. 적용 후 구조 변경은 V2 같은 새 파일에 기록합니다. |
| application.properties | 서버 주소·포트, DB 연결, MyBatis 매퍼 위치, 세션 쿠키 옵션입니다. |
| build.gradle, settings.gradle, gradle/wrapper, gradlew와 gradlew.bat | 프로젝트 이름, 빌드 의존성, Gradle 실행 도구입니다. bootJar는 React 결과물을 포함합니다. |
| frontend/package.json, package-lock.json, vite.config.js | React 패키지와 고정 버전, 빌드·개발 서버·API 연결 설정입니다. |
| compose.yml, .gitignore | 로컬 DB 실행 설정과 생성 파일 제외 규칙입니다. |
| checks/smoke.mjs | 별도 시험 DB에서 실제 HTTP 흐름을 검사하는 스크립트입니다. |

게시판 설정 변경과 글 쓰기는 같은 게시판 DB 행을 잠가 처리 순서를 맞춥니다. 관리자가 동시에 비활성화하면 후속 글 등록은 변경된 상태를 읽습니다. 번호 방식에서는 해당 요청 안에서 글 수와 묶음 조회가 같은 DB 스냅샷을 봅니다.
