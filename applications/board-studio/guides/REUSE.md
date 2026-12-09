# 다른 프로젝트에서 게시판 쓰기

사내 포털에서 팀 공지와 기술 지원을 운영한다고 가정합니다. 전체 프로젝트를 복사하면 관리자 화면과 로그인도 함께 가져갈 수 있습니다. 기존 서비스를 확장할 때는 React 화면이나 서버 기능을 골라 이식할 수 있습니다.

## 방법 1. 전체를 복사해 독립 실행

1. applications/board-studio 폴더를 새 프로젝트에 복사합니다. 빌드 결과와 node_modules는 다시 생성합니다.
2. settings.gradle과 frontend/package.json에서 이름을 바꾸고 frontend/index.html, App.jsx, styles.css에서 제목과 색을 수정합니다.
3. 전용 DB를 만들고 BOARD_DB_URL, BOARD_DB_USER, BOARD_DB_PASSWORD를 지정합니다. 서버 포트를 바꾸면 Vite 설정의 프록시 주소도 맞춥니다.
4. [실행 안내](START.md)에 따라 관리자 계정을 만들고 공지형, 질문·답변형을 생성합니다.
5. 화면 변경 뒤 npm --prefix frontend run build를 실행합니다. 별도 시험 DB에서 node checks/smoke.mjs도 실행합니다.

## 방법 2. 기존 React 앱에 화면 연결

frontend/src의 BoardAdmin.jsx, BoardList.jsx, PostDetail.jsx, PostForm.jsx, boardOptions.js, useLoad.js, api.js를 가져옵니다. 상위 앱의 BrowserRouter 아래에서 경로를 연결합니다.

```jsx
<Route path="/admin" element={<BoardAdmin session={session} />} />
<Route path="/boards/:slug" element={<BoardList session={session} />} />
<Route path="/boards/:slug/posts/:id" element={<PostDetail session={session} />} />
```

session에는 username, admin, csrfHeader, csrfToken이 들어갑니다. 기존 로그인에서 이 값을 구하거나 api.js의 인증 처리에 맞춰 연결하세요. 기존 스타일을 사용하려면 styles.css의 입력칸, 목록, 버튼 클래스를 참고합니다. URL에 접두사를 붙일 때는 라우팅 설정, 내부 링크, API 프록시를 함께 맞춥니다.

## 방법 3. 기존 Spring Boot 앱에 서버 기능 연결

[실행 예제와 따라 하기](SPRING-HOST.md)에서 정확한 복사 목록, 기존 사용자 연결, React 주소 설정을 확인할 수 있습니다.

1. BoardModels, BoardService, BoardController, BoardApiErrors, AccountDirectory, BoardMapper와 XML을 가져옵니다. 패키지를 바꾸면 XML의 namespace와 resultType도 변경합니다. MyBatis가 새 XML을 읽는 경로를 확인합니다.
2. 대상 앱 Flyway 버전 체계에 맞춰 새 마이그레이션을 추가합니다. 이미 accounts나 posts 테이블이 있으면 사용자 키·테이블 이름을 먼저 맞춥니다.
3. 현재 인증의 Authentication.getName()과 사용자 키를 연결합니다. ROLE_ADMIN과 게시판별 운영자 판정을 대상 권한에 연결합니다.
4. 기존 보안 설정에서 관리자 API를 관리자만 호출하게 합니다. 앱에서 이미 계정을 발급한다면 기존 발급 방식을 사용하고 React에 필요한 세션 값을 연결합니다.
5. 관리자 저장, 권한 제한, 원글·답글의 게시판 일치, 공지 고정, 답변 채택을 시험 DB로 검증합니다.

| 요청 | 화면에서 사용하는 값 |
|---|---|
| GET /api/session | username, admin, csrfHeader, csrfToken |
| GET /api/boards/{slug} | 유형, 페이징, 권한, 글자 수와 깊이 |
| GET /api/boards/{slug}/posts?q=... | posts, pinned, 번호 방식의 page와 totalPages, 또는 다음 커서 nextCursor |
| GET /api/boards/{slug}/posts/{id}/replies | 해당 글 직계 답글 목록과 다음 커서 |
| POST /api/boards/{slug}/posts | title, body, 답글의 parentId |
| POST /api/admin/boards · PUT /api/admin/boards/{slug} | 유형·권한·페이징이 포함된 설정 객체 |

기본 설정은 로컬에서 접속합니다. 운영 환경에 넣을 때는 운영 HTTPS와 세션 쿠키 설정을 적용하고 회원가입과 로그인 요청 제한을 대상 앱 정책에 맞춥니다. 트래픽이 많은 경우 번호 방식의 전체 건수 조회, 검색 SQL, 게시판 쓰기 잠금의 비용을 실제 데이터로 확인합니다.
