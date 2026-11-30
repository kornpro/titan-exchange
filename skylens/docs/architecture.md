# SkyLens 구조

## 업무 예시

김지훈이 HL8201의 관찰 기록을 제출하면 책임자의 검토 목록에 나타납니다. 책임자가 기록을 검토하면 휴대폰과 운영 현황이 같은 상태를 표시합니다.

## 용어

- Pinia: 화면에서 읽는 자료와 UI 상태를 보관합니다.
- API 서비스: Vue 화면과 서버 사이의 요청을 한곳으로 모읍니다.
- SSE: 서버가 변경된 상태를 연결된 브라우저에 전달합니다.
- 로컬 CA: 시연 장치가 노트북 HTTPS 인증서를 신뢰하도록 하는 공개 인증서의 발급자입니다.

## 실제 동작

Vue page → Pinia action → services/api.ts → server/index.mjs → state.mjs 순서로 실행됩니다. 서버는 상태 전환을 검증하고 프로파일별 저장소에 저장합니다. local은 임시 파일에 쓴 뒤 이름을 교체하고, staging/production은 Supabase DB에서 버전 조건부 갱신합니다. 저장 후 SSE로 모든 연결에 전체 상태를 보냅니다. 서버 재시작 시 선택한 저장소에서 상태를 읽습니다. local은 단일 서버만 지원합니다. 클라우드는 DB 버전 검사와 3초 폴링으로 인스턴스 사이 상태를 공유하지만 로그인 실패 제한은 아직 인스턴스별입니다.

사진·녹음은 API 업로드로 local에서는 `.runtime/media`, 클라우드에서는 비공개 Supabase Storage에 저장하고 기록에는 URL을 연결합니다. 녹음·촬영은 사용자가 버튼을 눌렀을 때만 시작하며 화면 이탈 시 장치 사용을 종료합니다. AI 버튼은 정해진 예문을 제공하며 근거 문서는 데모라고 표시합니다.

## 경계와 장애

공통 UI는 components, 화면 흐름은 views/pages, 공통 배치는 views/layout에 둡니다. 업무 상태 전환은 서버가 소유하고, 기기 초안은 브라우저가 소유합니다. 서버가 비밀번호와 계정 역할을 검사하고 세션 쿠키를 발급합니다. 정비사는 자기 배정 작업 제출, 책임자/관리자는 배정과 검토 권한을 가집니다. 센터 자료 읽기는 로그인한 팀 전체에 허용합니다.

서버 연결이 끊기면 SSE가 재연결합니다. 오프라인 제출 시 텍스트 요청을 현재 기기에 저장하고 사용자가 재전송합니다. 첨부 업로드 실패는 알림으로 표시하며 미디어 오프라인 큐는 없습니다. 실제 서비스 전환 시 Java 25/Gradle 서버, 인증/권한, DB 트랜잭션, 백업과 미디어 수명 정책을 추가해야 합니다.

## 변경 위치

- 메뉴/반응형 구조: views/layout/DefaultLayout.vue, style.css
- 작업/검토 화면: views/pages/Tasks.vue, Review.vue
- 촬영·녹음: Live.vue, stores/capture.ts
- 자료형/API: services/api.ts
- 상태 전환: server/state.mjs와 tests/state.test.mjs
- HTTPS: scripts/cert.mjs, server/index.mjs

참고한 sky-hub-agent-front는 Vue SFC, Pinia, Router, 공통 레이아웃, services 경계의 기준입니다. 게임·계정 데이터, 외부 인증 키, 기존 화면 자산은 복사하지 않았습니다.

환경 설정·세션 보관·배포와 장애 처리는 [프로파일/배포](deployment.md)를 참조하세요. Supabase Auth로 전환한 것이 아니라 기존 로그인 저장소를 Supabase DB로 옮겼습니다.
