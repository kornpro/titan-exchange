# SkyLens

항공 현장의 사진·음성·관찰 기록을 정비 책임자의 검토 화면으로 연결하는 로컬·클라우드 시연용 목업입니다.

## 시작하기

Node.js 22.12 이상과 OpenSSL이 필요합니다. local 프로파일은 최초 설치 후 실행 중 외부 API가 필요 없습니다. staging/production은 Supabase 연결을 위해 인터넷이 필요합니다.

```sh
cd /Users/david/IdeaProjects/titanproject/skylens
npm ci
npm run build
npm run cert
npm start
```

휴대폰에는 `certs/skylens-demo-ca.crt` 공개 인증서를 전달하고 신뢰 설정을 마친 후, 같은 Wi-Fi에서 기기·접속 화면의 QR 주소를 엽니다. 개인키(`*-key.pem`)는 절대 전달하지 않습니다. 최초 인증서 준비는 `npm run cert`이며 OS 신뢰 저장소를 자동 변경하지 않습니다. Wi-Fi/IP가 바뀌면 인증서 생성과 서버 실행을 다시 합니다.

노트북 전용 HTTP 미리보기까지 켜려면:

```sh
SKYLENS_HTTP_PREVIEW=1 npm start
```

이 옵션의 HTTP 주소는 `http://localhost:8085`이고 노트북에서만 열립니다. 휴대폰은 HTTPS 8443을 사용합니다. 인증서가 없으면 기본 서버가 HTTP로 실행되므로 카메라·마이크 제한 안내가 표시됩니다.

## 화면과 시연

1. 휴대폰에서 정비사, 노트북에서 정비 책임자 로그인 탭을 선택하고 각각의 아이디·비밀번호로 로그인합니다.
2. 점검 작업을 선택해 기록을 작성합니다. AI 초안은 준비된 예문이며 실제 분석이 아닙니다.
3. 현장 연결에서 카메라를 시작하고 사진을 저장합니다. 녹음은 60초 또는 사용자의 종료 버튼까지 기록합니다.
4. 점검 작업에서 검토 요청합니다. 다른 기기에 요청이 실시간 표시됩니다.
5. 책임자가 보완 요청 또는 검토 완료를 선택합니다. 운영 대시보드의 상태도 변경됩니다.
6. 매뉴얼 라이브러리에서 기록을 검색하고 시연용 문서를 확인합니다.

## 구성

- Vue 3 + TypeScript + Pinia + Vue Router + Vite
- `sky-hub-agent-front`의 Vue SFC/script setup, 공통 레이아웃, routes/stores/services/pages 분리 방식을 참고했습니다. 원본 프로젝트 파일은 변경하지 않았습니다.
- `src/views/layout`: 공통 메뉴·헤더·반응형 배치
- `src/views/pages`: 로그인, 운영 현황, 점검, 현장 연결, 검토, 지식, 접속
- `src/stores`: 서버 공유 상태와 기기별 작업 초안·첨부
- `src/services`: API 호출과 자료형
- `src/components`: 항공기 도식·상태·첨부 공통 UI
- `server`: Node.js 시연 서버, 환경별 파일/Supabase 저장, SSE 상태 알림
- `scripts/cert.mjs`: 로컬 CA와 IP SAN 인증서 생성

기존 Titan Gradle 빌드에 포함하지 않은 독립 실행 프로젝트입니다. 소스는 현재 상위 저장소의 `codex/low-latency-ha`에서 관리합니다. 별도 원격 저장소는 아직 생성하지 않았습니다. Java 25/Gradle 업무 서버는 후속 단계이며 이 버전의 서버는 Node.js입니다.

## 검증

```sh
npm run build
npm test
```

상세 검증과 제한은 [진행표](docs/progress.md), 연결 안내는 [휴대폰 연결](docs/mobile-setup.md)을 확인하세요.

`certs/`, `.runtime/`, `node_modules/`, `dist/`는 Git에서 제외합니다. 서버 데이터는 `.runtime/state.json`, 첨부는 `.runtime/media/`에 저장됩니다. 실행 데이터가 들어 있는 노트북을 교체하면 자동 이전되지 않습니다.

## 역할별 로그인

첫 서버 실행 시 계정 3개를 로컬에 생성합니다. 아이디는 `mechanic`(정비사), `supervisor`(정비 책임자), `admin`(운영 관리자)입니다. 각 계정의 무작위 비밀번호는 `.runtime/demo-accounts.json`에서 확인합니다. 이 파일과 해시 계정 저장소는 Git에서 제외되며 파일 소유자만 읽고 쓸 수 있습니다.

- 정비사: 자기 이름에 배정된 작업 제출·사진/음성 업로드. 검토/배정 API는 차단됩니다.
- 정비 책임자: 팀 작업 배정, 보완 요청, 기록 검토 완료. 로그인 후 검토 화면으로 이동합니다.
- 운영 관리자: 전체 대시보드와 배정/검토. 로그인 후 대시보드로 이동합니다.
- 로그인 탭과 계정 역할이 다르면 인증되지 않습니다. 비로그인 API/첨부 접근도 차단합니다.
- HttpOnly/SameSite 쿠키 세션은 8시간이며 HTTPS에서 Secure 속성을 사용합니다. 로그아웃 시 세션은 폐기됩니다. 로컬 서버 재시작은 세션을 폐기하지만 클라우드에서는 Supabase에 보관하여 만료 전까지 유지합니다.
- 같은 브라우저의 같은 주소 탭들은 쿠키를 공유합니다. 서로 다른 역할을 동시에 시연하려면 다른 기기 또는 브라우저 프로필을 사용합니다.

이 버전은 센터 전체 읽기 자료를 로그인 사용자에게 공유합니다. 역할별 쓰기 권한을 검사하지만 고객사별 자료 격리·계정 관리·비밀번호 변경/복구·MFA는 아직 없습니다. 로컬 시연 계정 체계이며 운영용 인증 완성을 의미하지 않습니다.

## 실행 프로파일

- `npm run start:local`: 노트북 파일 저장과 LAN 시연 (기본 `npm start`도 local).
- `npm run start:staging`: 스테이징 Supabase DB/비공개 파일 저장소.
- `npm run start:production`: 별도 운영 Supabase. 운영 업무 완성을 의미하지 않습니다.

[가입·설정·자료 이전·배포 안내](docs/deployment.md)에 전체 순서가 있습니다. 실제 외부 배포는 아직 수행하지 않았습니다. `.env.*.example`은 예시이며 비밀 설정 `.env.local/.env.staging/.env.production`은 Git에 포함하지 않습니다.
