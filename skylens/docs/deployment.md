# SkyLens 환경 분리와 스테이징 배포

## 업무 예시

개발자는 노트북에서 가상 작업을 수정합니다. CEO와 정비사는 인터넷의 스테이징 주소로 같은 목업을 시연합니다. 로컬 파일을 바꿔도 스테이징 자료는 바뀌지 않습니다. 스테이징 서버를 재시작해도 계정·로그인 세션·제출 기록·사진·음성은 Supabase에 남습니다.

## 용어와 환경

| 프로파일 | 실행 | 자료 보관 | 주소 |
|---|---|---|---|
| local (기본) | npm run start:local | .runtime 파일, 메모리 세션 | 노트북 HTTPS/LAN 또는 HTTP 미리보기 |
| staging | npm run start:staging | 별도 스테이징 Supabase DB/비공개 Storage | Render의 공개 HTTPS |
| production | npm run start:production | 별도 운영 Supabase DB/비공개 Storage | 별도 운영 HTTPS |

`interface/pom.xml`의 local/stg/prd 환경 분리 개념을 참고했습니다. SkyLens는 Maven 빌드 프로파일 대신 Node 실행 프로파일을 사용합니다. Vue 빌드는 세 환경에서 동일하며 같은 서버의 `/api`를 호출합니다. `NODE_ENV=production`은 Node 실행 최적화 설정이고 SkyLens 운영 프로파일을 의미하지 않습니다. Render 스테이징에도 NODE_ENV는 production입니다.

프로파일은 시작 명령 또는 `SKYLENS_PROFILE`로 선택합니다. `.env.local`, `.env.staging`, `.env.production` 중 선택한 파일만 읽고, 배포 서비스 환경변수가 파일 값보다 우선합니다. 실제 설정 파일은 Git 제외, 예제만 커밋합니다. `VITE_` 변수에는 비밀 키를 넣지 않습니다. cloud 설정 누락·잘못된 HTTPS 주소·DB 환경 표식 불일치·공개 Storage 버킷은 시작 오류가 됩니다. 로컬 저장으로 대체하지 않습니다.

## 사용자가 먼저 준비할 것

1. [Supabase](https://supabase.com/dashboard)에 가입하고 무료 프로젝트 `skylens-staging`을 생성합니다. DB 비밀번호는 비밀번호 관리자에 보관합니다. 서버 연결에는 DB 비밀번호가 아닌 Project URL과 서버용 Secret API key를 사용합니다.
2. [Render](https://dashboard.render.com/)에 가입하고 GitHub 저장소 `kornpro/titan-exchange` 접근을 연결합니다. 운영 프로젝트는 지금 만들 필요가 없습니다.
3. Supabase Project URL과 Secret key를 아래 로컬 `.env.staging` 및 Render 환경변수에 직접 입력합니다. 비밀 키를 채팅·소스·화면 캡처에 포함하지 않습니다. 새 `sb_secret_` 키를 권장하며 기존 service_role JWT도 지원합니다. anon/publishable 키는 서버 저장용으로 사용할 수 없습니다.

계정 가입/본인 인증/외부 서비스 약관 동의는 사용자가 진행합니다. 현재 실제 Supabase 프로젝트와 Render 서비스는 생성되지 않았습니다.

## 실제 배포 순서

1. 새 Supabase 프로젝트 SQL Editor에서 `supabase/001_storage.sql`을 실행합니다. 문서 테이블은 RLS를 켜고 anon/authenticated 접근을 철회합니다. 서버용 권한만 사용합니다. 버킷은 private입니다.
2. Render에서 Web Service를 만들고 아래 값을 설정합니다. Blueprint를 사용할 경우 경로는 `skylens/render.yaml`입니다. 자동 배포는 꺼두었습니다.

| 설정 | 값 |
|---|---|
| Branch | codex/low-latency-ha |
| Root Directory | skylens |
| Runtime / Plan | Node / Free |
| Build Command | npm ci && npm run build |
| Start Command | npm run start:staging |
| Health Check Path | /healthz |
| NODE_VERSION | 22 |
| NODE_ENV | production |
| SUPABASE_URL | 스테이징 Project URL |
| SUPABASE_SECRET_KEY | 서버용 Secret API key |
| SKYLENS_PUBLIC_URL | Render가 부여한 실제 https://…onrender.com 주소 (경로 없이) |

초기 데이터 입력 전 첫 배포는 시작 검사에서 실패할 수 있습니다. URL 확인 후 초기화를 완료하고 다시 배포합니다. Render가 지정하는 PORT를 사용하므로 Render에서는 수동 PORT 설정이 필요 없습니다. HTTPS는 Render가 종료하고 내부 Node 서버는 HTTP를 사용합니다. Secure 쿠키는 클라우드 프로파일에서 항상 설정합니다. 프록시 신뢰는 1단계이며 Render 앞에 별도 프록시를 추가하면 검토해야 합니다.

3. 로컬에서 예제를 복사하고 연결 정보를 입력합니다.

```sh
cd /Users/david/IdeaProjects/titanproject/skylens
cp .env.staging.example .env.staging
chmod 600 .env.staging
```

4. 새 스테이징 계정과 가상 작업으로 시작하려면 다음을 실행합니다. 기존 로컬 자료는 바뀌지 않습니다.

```sh
npm run cloud:init -- staging
```

초기 계정은 mechanic/supervisor/admin이며 새 무작위 비밀번호는 `.runtime/staging-setup/demo-accounts.json`에만 기록합니다. 서버에는 scrypt 해시만 저장합니다. Supabase Auth 제품으로 전환한 것은 아니며 기존 SkyLens 로그인 체계의 계정·세션 저장 위치를 옮긴 것입니다.

기존 로컬 기록과 계정을 그대로 옮겨야 한다면 **빈 스테이징 프로젝트에 위 명령 대신** 다음을 실행합니다. 실행 전에 로컬 서버를 멈추고 복사 중 기록 변경을 막습니다.

```sh
npm run cloud:init -- staging --from-local
```

이 명령은 계정 해시·상태·기록에 연결된 첨부를 복사합니다. 브라우저 초안과 로그인 중 세션은 복사하지 않습니다. 대상 DB가 이미 초기화되어 있으면 덮어쓰지 않고 중단합니다. 첨부 복사 도중 실패하면 DB 초기화 전까지는 다시 실행할 수 있으며 같은 이름의 원격 파일 내용이 다르면 중단합니다. 최종 DB 초기화는 한 번의 트랜잭션으로 처리합니다. 사용하지 않는 로컬 첨부는 복사하지 않습니다. 원본 파일은 삭제하지 않습니다.

5. Render에서 수동 배포합니다. `/healthz`가 staging/ok를 반환하는지, 두 기기의 로그인·기록 제출·첨부·검토가 동작하는지 확인합니다. Render 재시작 뒤 기록/첨부/세션이 유지되는지도 확인합니다. 휴대폰은 공개 HTTPS QR을 사용하고 인증서 설치 없이 카메라·마이크 권한만 허용합니다.

## 운영 프로파일

운영은 별도 Supabase 프로젝트에서 같은 SQL을 실행하고 `.env.production` 또는 별도 서비스 환경변수에 운영 값을 넣습니다. `npm run cloud:init -- production`은 빈 업무 상태와 별도 무작위 계정을 생성합니다. 로컬 데모 데이터 가져오기는 금지합니다. 운영용 Render 서비스는 자동 생성하지 않습니다. `production` 실행 구성이 있다는 것이 운영 서비스 완성을 의미하지 않습니다. 현재 UI/업무는 가상 항공 정비 목업이고 계정 관리·비밀번호 복구·MFA·고객사 격리·백업/복원·실제 항공 업무 검증은 별도입니다.

## 실제 동작과 장애 처리

브라우저 → Express 권한 검사 → 저장소 어댑터 → Supabase REST/Storage 순서입니다. 데이터는 `skylens_documents`의 profile/accounts/state/session-*에 저장합니다. 정비 상태는 기존 JSON 구조를 유지하고 DB version 조건부 갱신으로 동시 덮어쓰기를 막습니다. 충돌은 409로 반환하며 다시 조회 후 재시도합니다. 테이블 정규화와 대규모 운영 최적화는 이번 범위가 아닙니다.

세션 토큰 원문은 쿠키에만 있고 DB 키는 SHA-256 해시입니다. 계정 비밀번호는 scrypt입니다. 세션 만료는 8시간, 로그아웃은 DB 세션 삭제입니다. 만료 세션은 실행 중 시간당 정리합니다. 사진/음성은 private 버킷에 저장하고 로그인 확인 후 서버가 읽어 전달합니다. 브라우저에 Supabase 키나 공개 첨부 주소를 전달하지 않습니다.

같은 서버의 변경은 SSE로 전달합니다. 다른 서버 인스턴스의 변경은 연결 사용자가 있을 때 3초마다 DB 상태를 확인하여 전파합니다. 네트워크 오류가 있으면 늦어질 수 있습니다. Supabase 장애 때 로컬로 임시 저장하지 않고 오류를 반환합니다. 로그인 실패 제한은 인스턴스 메모리에 있어 서버 재시작 시 초기화되고 여러 인스턴스 간 공유되지 않습니다. 장기 세션 변경/대규모 운영을 보장하는 구성은 아닙니다.

## 검증 범위

- 통과: Vue 타입 검사와 빌드, 기존 실제 로컬 HTTP 통합 검사, 프로파일 입력 검증.
- 통과 (모의 Supabase): 상태·첨부 복원, 충돌 거부, 환경 혼동 거부, 초기화 덮어쓰기 차단, 비밀 키 헤더, 세션 해시 보관·재생성 후 복원·Secure 쿠키·로그아웃, 저장 장애 시 오류.
- 미검증: 실제 Supabase SQL/RLS/REST/Storage 연결, Render 배포/절전 후 복원, 클라우드 실제 두 기기 시험. 서비스 계정 생성 후 수행해야 합니다.

## 코드와 변경 위치

- server/config.mjs: 프로파일 선택과 검증
- server/storage.mjs: 로컬/Supabase 데이터·세션·첨부 저장
- server/auth.mjs: 계정 확인과 쿠키 세션
- scripts/init-cloud.mjs: 명시적 초기화와 로컬 자료 복사
- supabase/001_storage.sql: 테이블 권한과 비공개 버킷
- render.yaml: 스테이징 배포 정의
- tests/cloud.test.mjs: 외부 연결 없는 저장소 계약·인증 검사

공식 참고: [Supabase API 키](https://supabase.com/docs/guides/getting-started/api-keys), [Data REST API](https://supabase.com/docs/guides/api), [Storage 접근 제어](https://supabase.com/docs/guides/storage/security/access-control), [Render Blueprint](https://render.com/docs/blueprint-spec). 무료 사용량/절전 정책은 각 서비스 요금제에 따릅니다.
