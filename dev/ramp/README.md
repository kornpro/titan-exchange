# On-Off Ramp를 로컬에서 실행하기

실제 돈이나 메인넷 코인을 보내지 않습니다. **모의 외부 입금 → 고정 견적 교환 → 모의 외부 지급**을 확인합니다.
회사마다 미리 정한 입금처·수취처만 사용합니다. 실제 Bitcoin Core 출금 경로는 기존 bitcoin 모듈에 있으며 이번 Ramp 모의 지급과 자동 연결하지 않습니다.
업무와 코드의 쉬운 설명은 문서 저장소 `development/performance-ha/stage10-ramp.md`에 있습니다.

## 1. 먼저 자동 실습

JDK 25, Python 3, Docker, OpenSSL을 준비하고 소스 루트에서 실행합니다.

```sh
PARTNER_TEST_FILTER='*Ramp*DatabaseTest' python3 dev/partner/verify.py
```

별도 임시 PostgreSQL 18.1에서 회사·가상 자금·계약을 준비합니다.
실제 HTTPS Python 프로세스를 띄워 지급 응답 유실과 재시작을 확인하며, 실행기가 만든 자원만 정리합니다.
사용 중인 개발 DB에는 테스트 자금을 넣지 않습니다. 테스트 통과가 실제 금융기관 승인을 뜻하지 않습니다.

## 2. 모의 기관을 직접 켜기

Python 표준 라이브러리만 사용하므로 pip 설치는 없습니다.
소스 루트에서 아래 인증서·서명 키·실행 파일을 만듭니다. `dev/runtime`은 Git에서 제외됩니다.

```sh
mkdir -p dev/runtime/ramp
chmod 700 dev/runtime/ramp
openssl req -x509 -newkey rsa:2048 -nodes -days 7 \
  -keyout dev/runtime/ramp/provider.key -out dev/runtime/ramp/provider.crt \
  -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost'
chmod 600 dev/runtime/ramp/provider.key
python3 - <<'PY'
import base64, os, secrets
from pathlib import Path
os.umask(0o077)
Path('dev/runtime/ramp/secret').write_text(base64.b64encode(secrets.token_bytes(32)).decode())
Path('dev/runtime/ramp/mode.json').write_text('{}')
PY
python3 dev/ramp/provider.py --port 18448 \
  --cert dev/runtime/ramp/provider.crt --key dev/runtime/ramp/provider.key \
  --key-id local-ramp --secret-file dev/runtime/ramp/secret \
  --database dev/runtime/ramp/provider.sqlite --mode-file dev/runtime/ramp/mode.json
```

이 터미널은 켜 둡니다. SQLite는 모의 기관이 기억하는 입금·지급 장부입니다. 재시작 때 같은 파일을 유지합니다.
주소는 `https://localhost:18448`입니다. 브라우저용 홈페이지가 아니라 서명된 단계별 API입니다.

## 3. Java 앱과 신뢰 저장소 연결

기존 관리자 로그인·파트너 API·거래 엔진이 준비되어 있어야 합니다.
실습용 신뢰 저장소에 위 인증서를 넣습니다. JDK 전역 파일을 수정하거나 TLS 검증을 끄지 않습니다.
다른 로컬 인증서가 들어 있는 실습 저장소를 이미 사용하면 그 저장소에 새 별칭만 추가합니다.

```sh
cp "$JAVA_HOME/lib/security/cacerts" dev/runtime/ramp/truststore
"$JAVA_HOME/bin/keytool" -importcert -noprompt -alias ramp-local \
  -file dev/runtime/ramp/provider.crt -keystore dev/runtime/ramp/truststore -storepass changeit
export PARTNER_API_ENABLED=true
export RAMP_API_ENABLED=true
export RAMP_WORKER_ENABLED=true
export RAMP_PROVIDER_URL=https://localhost:18448
export RAMP_PROVIDER_KEY_ID=local-ramp
export RAMP_PROVIDER_SECRET="$(cat dev/runtime/ramp/secret)"
export RAMP_WORKERS=1
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Djavax.net.ssl.trustStore=$PWD/dev/runtime/ramp/truststore -Djavax.net.ssl.trustStorePassword=changeit"
```

`RAMP_SYSTEM_ACTOR_ID`에는 기존 DB의 활성 SYSTEM 주체 ID,
`TRANSFER_CLEARING_ACCOUNT_ID`와 `TITAN_TRADING_FEE_ACCOUNT_ID`에는 활성 청산/수수료 계정이 필요합니다.
값을 임의로 꾸며 넣지 않습니다. IntelliJ DB 콘솔에서 아래 읽기 조회로 확인할 수 있습니다.

```sql
SELECT id,subject FROM exchange.principals WHERE kind='SYSTEM' AND enabled;
SELECT id,kind FROM exchange.accounts WHERE kind IN ('EXTERNAL_CLEARING','FEE') AND status='ACTIVE';
SELECT id,symbol,base_asset,quote_asset FROM exchange.markets;
```

공급자 재고에는 사전 자금을 가진 **별도 고객형 계정**을 사용합니다. 회사 자신의 계정과 같을 수 없습니다.
시장 base 자산을 가상자산, quote 자산을 모의 법정화폐로 정한 실습 계약입니다. `TBASE/TQUOTE`는 테스트용 이름입니다.
실제 자산 종류·은행 계좌·체인 주소를 자동 판별하지 않습니다.
계정·자금이 준비되지 않았다면 1번 자동 실습부터 실행하세요. 기존 입금/원장 절차로 준비하며 balances를 임의로 고치지 않습니다.

## 4. 관리자 계약과 API 키

1. 기존 앱 실행 구성을 위 환경 변수와 JVM 신뢰 저장소 옵션으로 실행합니다. 기본 API/작업자는 false입니다.
2. `https://localhost:18443/admin/ramps/ui`를 엽니다. `RAMP_MANAGE` 권한이 필요합니다.
3. 회사·시장·공급자 계정·고정 가격·수수료·최소/최대 금액·시간을 입력합니다.
4. 입금처 `sim-source`, 수취처 `sim-beneficiary`를 지정하고 회사/주소 검토 표시와 사유를 남깁니다. 이 표시는 교육용 승인입니다.
5. 파트너 관리 화면에서 **조회 + Ramp** 권한을 가진 새 키를 발급합니다. 기존 주문/정산 키에는 Ramp 권한이 자동으로 붙지 않습니다.
6. 키를 `dev/runtime/partner/api-token` 같은 보호된 파일에 저장하고 권한을 600으로 제한합니다. 명령줄/스크린샷/로그에 붙여 넣지 않습니다.

## 5. 견적을 보고 수락하기

먼저 시장 UUID를 지정하여 견적을 만듭니다. API 키에는 조회 권한도 있어야 상태와 원래 요청 결과를 볼 수 있습니다.

```sh
python3 dev/ramp/client.py quote --request-id ramp-quote-001 \
  --market-id '<시장 UUID>' --direction ON --amount 101 \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
python3 dev/ramp/client.py status --ramp-id '<응답의 rampId>' \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
python3 dev/ramp/client.py accept --request-id ramp-accept-001 --ramp-id '<같은 rampId>' \
  --ca dev/runtime/certs/localhost.crt --token-file dev/runtime/partner/api-token
```

견적과 수락은 서로 다른 작업이므로 서로 다른 요청 번호를 씁니다. 같은 작업을 재전송할 때는 원래 번호를 유지합니다.
응답의 `rampId`가 전체 업무 번호입니다. 모의 기관은 기본 설정에서 입금과 지급을 자동 확인합니다.
`status`를 다시 실행하여 `FUNDING → READY_TRADE → PAYOUT → COMPLETED`를 확인합니다.
약 60초 뒤 자동 대사가 진행되면 `check_status=MATCH`가 됩니다.
OFF 실습은 direction을 OFF로, amount를 보낼 가상자산 수량으로 바꿉니다.

202나 통신 끊김이면 `result --request-id '<원래 번호>'`로 확인합니다.
새 번호로 다시 수락하거나 지급을 요청하지 않습니다.

## 6. 장애를 직접 바꾸기

`dev/runtime/ramp/mode.json`의 JSON을 변경하면 다음 호출부터 적용됩니다. 예:

```json
{"FUNDING":"CONFIRMED","PAYOUT":"DROP_RESPONSE_AFTER_COMMIT","REFUND":"CONFIRMED"}
```

| 모드 | 동작 |
|---|---|
| CONFIRMED | 해당 단계의 계약 금액을 확인 완료 |
| PENDING | 확인 대기. 입금은 기한이 지나면 EXPIRED로 닫힘 |
| PARTIAL | 정수 단위 절반만 확인. 입금이면 최종 부분 입금으로 처리되어 환불 대상 |
| REJECTED | 미지급/미입금 부분을 거절. 이미 확인한 지급액은 유지 |
| DROP_RESPONSE_AFTER_COMMIT | SQLite 저장 뒤 POST 응답만 유실. GET으로 확인 가능 |
| TAMPER_SIGNATURE | 서명이 틀린 응답. 앱은 지급/입금 확정 근거로 믿지 않음 |
| WRONG_ASSET | 서명은 맞지만 다른 자산 응답. REVIEW 또는 대사 불일치 |
| LATE_FUNDING | 입금 기한 뒤에도 입금을 확인하는 모의 위반 상황. 앱은 교환 대신 환불 |

확정/거절된 단계를 모드 변경으로 되돌리지는 않습니다. 새 상황은 새 견적으로 실험합니다.
같은 지급의 확인에는 같은 Ramp 번호를 유지합니다. 환불 REJECTED는 예약금을 유지하고 REVIEW에서 멈춥니다.
관리자는 RESUME으로 조회부터 재개하며 CHECK는 완료 건의 입금·지급과 원장을 다시 대조합니다.
교환 뒤 지급 거절은 교환 취소가 아닙니다. 남은 출력 자산이 회사의 사용 가능 잔고로 돌아오며 교환 수수료는 유지됩니다.

## 7. 종료

앱의 Ramp 작업자를 먼저 멈춘 뒤 모의 기관을 Ctrl+C로 종료합니다. 앱의 추가 RAMP_* 설정과 실습 신뢰 저장소 옵션을 제거한 뒤 기존 구성으로 재시작합니다.
확정 금융 기록과 SQLite를 자동 삭제하지 않습니다. 알 수 없는 지급을 취소로 표시하지 않습니다.
실제 은행·메인넷, 법적 심사, 호가창 주문 기반 환전은 이 모의 RFQ 버전의 범위 밖입니다.
