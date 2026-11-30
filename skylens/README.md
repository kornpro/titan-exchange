# SkyLens

항공 현장의 사진·음성·관찰 기록을 정비 책임자의 검토 화면으로 연결하는 로컬 시연용 목업입니다.

## 시작하기

Node.js 22.12 이상과 OpenSSL이 필요합니다. 최초 설치만 인터넷이 필요하며 실행 중 외부 CDN/API를 호출하지 않습니다.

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

1. 휴대폰에서 정비사, 노트북에서 정비 책임자를 선택합니다. 실제 계정 인증이 아닌 역할별 데모 진입입니다.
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
- `server`: Node.js 로컬 시연 서버, 파일 저장, SSE 상태 알림
- `scripts/cert.mjs`: 로컬 CA와 IP SAN 인증서 생성

기존 Titan Gradle 빌드에 포함하지 않은 독립 실행 프로젝트입니다. 소스는 현재 상위 저장소의 `codex/low-latency-ha`에서 관리합니다. 별도 원격 저장소는 아직 생성하지 않았습니다. Java 25/Gradle 업무 서버는 후속 단계이며 이 버전의 서버는 Node.js입니다.

## 검증

```sh
npm run build
npm test
```

상세 검증과 제한은 [진행표](docs/progress.md), 연결 안내는 [휴대폰 연결](docs/mobile-setup.md)을 확인하세요.

`certs/`, `.runtime/`, `node_modules/`, `dist/`는 Git에서 제외합니다. 서버 데이터는 `.runtime/state.json`, 첨부는 `.runtime/media/`에 저장됩니다. 실행 데이터가 들어 있는 노트북을 교체하면 자동 이전되지 않습니다.
