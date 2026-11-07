# 모의 파트너 회사와 연결하기

다른 회사가 전용 API 키로 주문하고, Titan이 HTTPS로 결과를 통지하는 실습입니다.
실제 회사·은행·운영 자산에 연결하지 않습니다. 전체 설명은 문서 저장소의
`development/performance-ha/stage8-partner-api.md`를 읽으세요.

## 1. 먼저 자동 실습으로 확인

JDK 25의 JAVA_HOME, Python 3, Docker Desktop, OpenSSL이 필요합니다.
macOS에서는 기존 환경 안내처럼 Homebrew OpenSSL 3을 PATH 앞에 둡니다.
소스 저장소 루트에서 실행합니다.

```sh
python3 dev/partner/verify.py
python3 dev/partner/test_receiver.py
```

첫 명령은 PostgreSQL 18.1 임시 컨테이너를 만들고 API·관리자·HTTPS 콜백 검증 후 제거합니다.
사용 중인 개발 DB를 수정하지 않습니다. 가상 잔고는 이 임시 DB 안에서만 준비합니다.
두 번째는 HTTPS 수신기의 서명·중복 제거·재시작 후 중복 제거를 확인합니다.
전체 일반 DB 회귀 검사는 `PARTNER_TEST_FILTER='*' python3 dev/partner/verify.py`입니다.
이 실행은 테스트 컨텍스트 8개, 풀당 연결 5개로 제한하여 임시 DB의 연결 수 고갈을 방지합니다.
`./gradlew test bootJar`는 단위 검사와 실행 파일 생성입니다.

## 2. 수신 회사를 직접 실행

실습 파일은 Git에서 제외한 `dev/runtime/partner`에만 둡니다.
인증서와 키는 다음 명령으로 **사용자 PC에서 새로 생성**합니다.

```sh
mkdir -p dev/runtime/partner
chmod 700 dev/runtime/partner
openssl req -x509 -newkey rsa:2048 -nodes -days 7 \
  -keyout dev/runtime/partner/receiver.key \
  -out dev/runtime/partner/receiver.crt \
  -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost'
python3 - <<'PY'
import base64, json, os, secrets
from pathlib import Path
os.umask(0o077)
Path('dev/runtime/partner/keys.json').write_text(json.dumps({
    'local-v1': base64.b64encode(secrets.token_bytes(32)).decode(),
    'local-v2': base64.b64encode(secrets.token_bytes(32)).decode()
}))
PY
chmod 600 dev/runtime/partner/receiver.key
python3 dev/partner/receiver.py --port 18446 \
  --cert dev/runtime/partner/receiver.crt --key dev/runtime/partner/receiver.key \
  --keys dev/runtime/partner/keys.json --database dev/runtime/partner/received.sqlite
```

수신 주소는 `https://localhost:18446/hook`입니다. 별도 터미널에서
`curl --cacert dev/runtime/partner/receiver.crt https://localhost:18446/health`로 확인합니다.
실행한 터미널에서 Ctrl+C로 종료합니다. SQLite 파일을 유지하면 재시작해도 중복 기록이 남습니다.
실제 회사는 수신 번호 저장과 자기 업무 반영을 같은 DB 트랜잭션으로 묶어야 합니다.

## 3. Titan이 수신 인증서를 신뢰하도록 설정

기존 JDK 전역 인증서를 수정하지 않고 실습용 신뢰 저장소를 만듭니다.
아래 예의 `changeit`은 JDK 기본 인증서 저장소 비밀번호이며 API 키나 서명 키가 아닙니다.

```sh
cp "$JAVA_HOME/lib/security/cacerts" dev/runtime/partner/truststore
"$JAVA_HOME/bin/keytool" -importcert -noprompt -alias partner-local \
  -file dev/runtime/partner/receiver.crt \
  -keystore dev/runtime/partner/truststore -storepass changeit
```

기존 로컬 인증 서버의 인증서도 신뢰해야 하는 구성이라면 `dev/runtime/certs/localhost.crt`를
서로 다른 alias로 같은 저장소에 추가합니다. 인증서 검증을 끄는 방법을 사용하지 않습니다.
앱 실행 환경에 아래 항목을 추가합니다. 이미 쓰는 JAVA_TOOL_OPTIONS는 유지합니다.

```sh
export PARTNER_API_ENABLED=true
export PARTNER_CALLBACKS_ENABLED=true
export PARTNER_CALLBACK_HOSTS=localhost
export PARTNER_CALLBACK_SECRETS="$(cat dev/runtime/partner/keys.json)"
export PARTNER_CALLBACK_WORKERS=2
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djavax.net.ssl.trustStore=$PWD/dev/runtime/partner/truststore -Djavax.net.ssl.trustStorePassword=changeit"
```

기존 개발 환경 안내대로 앱을 재시작합니다. 환경 변수에는 비밀값이 있으므로 출력·공유하지 않습니다.
DB 마이그레이션 V40은 앱 시작 시 적용됩니다. 처음 등록된 파트너의 잔고는 0입니다.

## 4. 관리자에서 회사와 출입증 만들기

기존 관리자 로그인 후 `https://localhost:18443/admin/partners/ui`로 이동합니다.
SUPERADMIN 또는 PARTNER_MANAGE 권한이 필요합니다.
회사 코드, 분당 한도, 위 콜백 URL, `local-v1`, 변경 이유를 입력합니다.
조회·주문 키를 발급하고 한 번 표시되는 값을 `dev/runtime/partner/api-token` 파일에 직접 보관합니다.
`chmod 600 dev/runtime/partner/api-token`으로 접근을 제한합니다. 키를 대화나 Git에 붙여 넣지 않습니다.

```sh
python3 dev/partner/client.py balances \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
python3 dev/partner/client.py order --request-id example-001 \
  --market TBASE-TQUOTE --price 100 --quantity 1 \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
python3 dev/partner/client.py result --request-id example-001 \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
```

시장 코드는 실제 준비한 모의 시장에 맞춥니다. 잔고가 없다면 자금 부족 거절이 정상입니다.
기존 입금/원장 절차로 모의 자금을 준비하며 DB 잔고를 임의로 바꾸지 않습니다.
응답을 못 받으면 **같은 request-id**로 조회·재시도합니다. 번호를 새로 만들지 않습니다.
수신기 SQLite는 통지 번호를 영속 보관합니다. 동일한 통지를 다시 받아도 한 번만 저장합니다.
키 교체는 새 키 사용 확인 후 옛 키 폐기 순서입니다. 콜백 키는 관리자에서 `local-v2`로 바꾸고
진행 중인 이전 키 발송이 끝날 때까지 수신기 keys.json에 두 키를 유지합니다.

## 5. 원래 구성으로 돌아가기

앱을 종료하고 위 PARTNER_*와 추가한 JVM trustStore 옵션을 제거한 뒤 기존 설정으로 실행합니다.
API·발송의 기본값은 false입니다. 수신기는 Ctrl+C로 종료합니다.
DB의 감사·처리 기록은 자동 삭제하지 않습니다. 실습 인증서·키·SQLite는 모두 로컬 파일입니다.
이번 검증은 로컬 모의 연결이며 실사용 파트너 인증, 운영 송신 정책, 부하 수치 검증과 구분합니다.
