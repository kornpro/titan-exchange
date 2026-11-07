# 9단계 모의 금융기관으로 정산하기

실제 돈을 보내지 않습니다. Titan의 정산 상태·원장과 별도 Python 금융기관의 SQLite 기록을 대조합니다.
자세한 업무 설명은 문서 저장소 `development/performance-ha/stage9-settlement.md`에 있습니다.

## 1. 가장 쉬운 자동 실습

기존 JDK 25, Python 3, Docker, OpenSSL 3을 준비합니다. 소스 저장소 루트에서:

```sh
PARTNER_TEST_FILTER='*Settlement*DatabaseTest' python3 dev/partner/verify.py
```

독립 임시 PostgreSQL 18.1에서 정산 금액과 권한을 검사합니다.
HTTPS 실습은 인증서·서명 키·SQLite를 임시 폴더에 만들고 Java와 Python을 실제로 연결합니다.
지급 후 응답 유실 → 금융기관 재시작 → 같은 번호 조회 → 내부 지급 확정 순서를 자동 검증합니다.
검사가 만든 컨테이너만 제거합니다. 사용 중인 개발 DB에는 가상 잔고를 넣지 않습니다.

## 2. 금융기관을 직접 실행

```sh
mkdir -p dev/runtime/settlement
chmod 700 dev/runtime/settlement
openssl req -x509 -newkey rsa:2048 -nodes -days 7 \
  -keyout dev/runtime/settlement/provider.key \
  -out dev/runtime/settlement/provider.crt \
  -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost'
python3 - <<'PY'
import base64, os, secrets
from pathlib import Path
os.umask(0o077)
Path('dev/runtime/settlement/secret').write_text(base64.b64encode(secrets.token_bytes(32)).decode())
Path('dev/runtime/settlement/mode').write_text('CONFIRMED')
PY
chmod 600 dev/runtime/settlement/provider.key
python3 dev/settlement/provider.py --port 18447 \
  --cert dev/runtime/settlement/provider.crt --key dev/runtime/settlement/provider.key \
  --key-id local-bank --secret-file dev/runtime/settlement/secret \
  --database dev/runtime/settlement/provider.sqlite --mode-file dev/runtime/settlement/mode
```

Ctrl+C로 종료합니다. SQLite를 유지하면 재시작 후에도 같은 정산 번호를 기억합니다.
HTTP 포트는 localhost:18447이며 모든 정산 요청은 HTTPS와 서명을 요구합니다.
별도 pip 설치는 필요하지 않습니다. Python 표준 ssl/sqlite3/decimal 모듈을 사용합니다.

## 3. Titan 실행 설정

8단계 파트너 API와 기존 관리자 로그인·거래 엔진이 준비되어 있어야 합니다.
실습용 신뢰 저장소에 provider.crt를 추가합니다. JDK 전역 인증서를 수정하지 않습니다.
기존 로컬 인증 서버·파트너 콜백 인증서도 함께 쓰면 각 인증서를 같은 실습 저장소에 유지합니다.

```sh
cp "$JAVA_HOME/lib/security/cacerts" dev/runtime/settlement/truststore
"$JAVA_HOME/bin/keytool" -importcert -noprompt -alias settlement-local \
  -file dev/runtime/settlement/provider.crt \
  -keystore dev/runtime/settlement/truststore -storepass changeit
export PARTNER_API_ENABLED=true
export SETTLEMENT_API_ENABLED=true
export SETTLEMENT_WORKER_ENABLED=true
export SETTLEMENT_PROVIDER_URL=https://localhost:18447
export SETTLEMENT_PROVIDER_KEY_ID=local-bank
export SETTLEMENT_PROVIDER_SECRET="$(cat dev/runtime/settlement/secret)"
export SETTLEMENT_WORKERS=1
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djavax.net.ssl.trustStore=$PWD/dev/runtime/settlement/truststore -Djavax.net.ssl.trustStorePassword=changeit"
```

`SETTLEMENT_SYSTEM_ACTOR_ID`에는 기존 DB의 활성 SYSTEM 주체 ID가 필요합니다.
`TRANSFER_CLEARING_ACCOUNT_ID`와 `TITAN_TRADING_FEE_ACCOUNT_ID`에는 활성 청산·수수료 계정을 지정합니다.
ID를 임의로 꾸며 넣지 않습니다. 기존 로컬 환경의 입출금 작업자·청산 계정을 재사용할 수 있습니다.
IntelliJ의 DB 콘솔에서 `SELECT id,subject FROM exchange.principals WHERE kind='SYSTEM' AND enabled`와
`SELECT id,kind FROM exchange.accounts WHERE kind IN ('EXTERNAL_CLEARING','FEE') AND status='ACTIVE'`로 기존 ID를 확인할 수 있습니다.
초보자는 1번 자동 실습부터 실행하면 필요한 주체와 가상 자금을 임시 DB에서 모두 준비해 줍니다.

비밀값은 실행 환경에서만 읽고 화면·로그·Git에 출력하지 않습니다.
서명 키 변경은 작업자를 잠시 끄고 양쪽 설정을 맞춘 뒤 같은 SQLite로 금융기관과 작업자를 재시작합니다.
조회와 재시도는 같은 정산 번호를 유지합니다.

## 4. 관리자가 준비하는 것

1. 기존 관리자 로그인 후 `https://localhost:18443/admin/settlements/ui`를 엽니다.
2. 파트너 ID, 자산, `sim-company-a` 같은 모의 수취인, 고정 수수료, 최소/최대 금액, 시간대, 마감을 저장합니다.
3. 파트너 관리 화면에서 **외부 정산 신청·취소 권한**을 가진 새 API 키를 발급합니다.
4. 파트너의 기존 입금·원장 절차로 가용 잔고를 준비합니다. 회사 등록만으로 돈이 생기지 않습니다.

정산 계약/승인 권한은 `SETTLEMENT_MANAGE`입니다. 기본 SUPERADMIN에만 부여합니다.
기존 조회/주문 키에는 정산 권한이 자동으로 추가되지 않습니다.

## 5. 회사가 신청하는 예

```text
POST /partner/v1/settlements
Authorization: Bearer <정산 권한 키>
Content-Type: application/json

{"requestId":"company-pay-001","asset":"TQUOTE","amount":"100"}
```

직접 키를 명령줄에 붙여 넣는 대신 아래 호출 도구를 사용합니다.

```sh
python3 dev/settlement/client.py request --request-id company-pay-001 --asset TQUOTE --amount 100 \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
python3 dev/settlement/client.py result --request-id company-pay-001 \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
```

응답의 settlementId를 관리자 화면에서 승인하면 외부 조회·전송이 시작됩니다.
202나 통신 끊김은 실패 확정이 아닙니다. 원래 requestId로 결과를 조회합니다.
정산 자체의 현재 상태는 `GET /partner/v1/settlements/{settlementId}`로 확인합니다.

## 6. 장애 상황을 직접 바꾸기

실행 중 `dev/runtime/settlement/mode` 파일을 아래 단어 하나로 바꿉니다. 새 호출부터 적용됩니다.

| 모드 | 모의 금융기관 동작 |
|---|---|
| CONFIRMED | 원금 전액·약정 수수료 지급 완료 |
| ACCEPTED | 접수만 하고 지급 대기 |
| PARTIAL | 원금 절반을 정수 단위로 내림하여 누적 지급, 수수료 0 |
| REJECTED | 이미 지급한 누적 금액 유지, 남은 지급 거절, 수수료 0 |
| DROP_RESPONSE_AFTER_COMMIT | 지급을 저장하고 POST 응답만 끊기. GET은 확정 기록 반환 |
| TAMPER_SIGNATURE | 응답 서명을 틀리게 보내기. Titan은 지급 근거로 믿지 않음 |
| WRONG_ASSET | 다른 자산을 응답. Titan은 자금을 추가 변경하지 않고 대사 불일치로 기록 |

이미 확정된 지급을 ACCEPTED/PARTIAL로 되돌리지는 않습니다. 새 실험에는 새 requestId를 사용합니다.
기존 지급의 재시도에는 반드시 기존 번호를 유지합니다.
반복 불명확은 최대 10번 뒤 REVIEW에서 멈춥니다. 관리자는 사유를 적고 RESUME으로 조회를 재개합니다.
CONFIRMED/REJECTED 후 약 60초 뒤 자동 대사를 하며 관리자 CHECK로 다시 요청할 수도 있습니다.

## 7. 종료와 기존 환경 복귀

금융기관 터미널에서 Ctrl+C, 앱을 종료한 뒤 추가 SETTLEMENT_* 설정과 실습 trustStore 옵션을 제거합니다.
기존 실행 설정으로 앱을 재시작하면 정산 API/작업자 기본값은 false입니다.
개발 DB의 확정 금융·감사 기록은 자동 삭제하지 않습니다. 불명확한 지급을 취소로 바꾸지 않습니다.
실제 은행·외부 운영 파트너·법정화폐 송금 연결은 이번 실습 범위가 아닙니다.
