# 통합 실행 명령

새 PC에서는 [처음 설치·로그인·거래 확인 안내](START-HERE.md)를 먼저 읽으세요. `bash dev/setup.sh --install --start`로 없는 도구 설치와 전체 시작을 이어서 실행합니다.
`./dev/env.sh up --profile full`로 일반 개발 서비스를 백그라운드에서 함께 시작합니다. 준비 후 입력창이 돌아오며 터미널을 닫아도 유지됩니다. 종료는 `./dev/env.sh stop --profile full`입니다.
아래 개별 스크립트 안내도 계속 사용할 수 있습니다.

외래 키 제거 후 참조 점검·앱 DB 권한·대용량 설정은 [DB 실행 안내](postgres/README.md)를 참고하세요.

# 로컬 통합 실습

새 컴퓨터 설치부터는 [IntelliJ 기준 전체 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/environment/README.md)를 따릅니다. Java·Docker·보조 도구 설치, SDK·Gradle JVM, 각 서비스, 디버깅·종료를 설명합니다.

처음 사용한다면 [단계별 실행·로그인·오류 해결 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/local-integration-guide.md)를 먼저 읽으세요.

**접속 주소는 https://localhost:18443/admin 입니다.** `http://`는 이 포트에서 동작하지 않습니다. `requires TLS`는 주소 문제이고, `ERR_CERT_AUTHORITY_INVALID`는 개발 인증서 신뢰 문제입니다. 내장 브라우저에서 인증서 오류로 멈추면 Chrome에서 정확한 HTTPS 주소를 직접 열어 경고를 확인하세요. 인증서 경고 확인과 진행은 사용자가 직접 해야 합니다.

운영 프로그램은 그대로 실행하고 주변 인증·DB·알림 수신 환경을 로컬에 준비합니다. Java 25, Docker Compose, Python 3, OpenSSL이 필요합니다.

```sh
# JAVA_HOME을 JDK 25 경로로 설정한 뒤 저장소 루트에서 실행
./dev/start.sh
```

준비 완료 문구가 나오면 다른 터미널에서 실행합니다.

```sh
python3 dev/smoke.py
```

관리자 화면은 `https://localhost:18443/admin`입니다. 로그인 ID는 `operator`, 비밀번호는 생성된 `dev/runtime/access.json`의 operator 값입니다. buyer·seller도 각각 별도 비밀번호를 사용합니다. 이 파일을 Git이나 대화에 공유하지 않습니다.

로컬 자체 서명 인증서는 30일 유효합니다. 브라우저에서 최초 접속 시 `localhost:18443`과 인증 서버 `localhost:18444`에 인증서 경고가 나타날 수 있습니다. 이 개발 주소와 생성된 인증서를 확인한 후에만 해당 사이트 예외를 허용하세요. 전역 인증서 검증 해제나 OS 신뢰 저장소 변경은 하지 않습니다. 자동 실습은 생성한 인증서를 명시적으로 신뢰하며 TLS 검증을 유지합니다.

앱과 수신기는 실행 터미널의 Ctrl+C로 종료합니다. DB와 인증 서버는 별도로 종료합니다.

```sh
./dev/services.sh stop
```

다시 `./dev/start.sh`를 실행하면 기존 가상 잔고·거래·수신 이력을 보존합니다. 자동 초기화·볼륨 삭제는 하지 않습니다. 두 실행을 동시에 시작하지 마세요. 일반 개발 DB(titan), 테스트 DB(titan_test)와 별도의 titan_demo DB·Compose 프로젝트를 사용합니다.

자세한 흐름·파일 설명·제약은 [개발 환경 통합 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/local-integration-guide.md)에 있습니다.

개발 시작 자금은 `opening-ledger.sql`로 출처를 기록합니다. 기존 고객 잔고는 바꾸지 않으며, 알려진 초기 금액과 기존 원장으로 현재 잔고를 설명할 수 없으면 시작을 중단합니다. 관리자 **잔고 대사**에서 계정·자산별 누적 원장과 현재 잔고를 비교할 수 있습니다.


개발 서버는 초기 자금·개시 원장 준비 후 정기 잔고 점검을 켭니다. 관리자 ‘정기 점검’에서 확인하세요. 한 회차 종료 후 기본 3600초를 기다리며, 필요하면 `RECONCILIATION_INTERVAL_SECONDS`(최소 60)를 설정합니다. `RECONCILIATION_ITEMS_PER_TICK`(기본 50)은 한 번 깨어나서 순차 처리할 최대 항목 수입니다. 전체 실습은 정기 점검이 켜진 상태를 전제로 합니다.

출금 화면은 최신 앱을 시작한 뒤 `https://localhost:18443/admin/withdrawals`에서 확인합니다. 모의 TQUOTE 출금 규칙을 준비하려면 별도 터미널에서 다음을 실행합니다. 기존 잔고·규칙은 덮어쓰지 않습니다.

```sh
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo <dev/withdrawal-rules.sql
```

새 개발 인증 서버에는 `withdrawals:read`, `withdrawals:write` scope가 포함됩니다. 이미 생성한 Keycloak realm은 재시작만으로 import 설정이 갱신되지 않습니다. 기존 realm에는 두 OpenID Connect client scope를 추가하고 `Include in token scope`를 켠 뒤 `titan-demo-cli`의 default client scopes에 연결해야 합니다. 새 토큰의 scope를 확인하세요. 이 작업 때문에 기존 DB나 인증 서버 볼륨을 삭제하지 않습니다. 자세한 요청·응답은 [출금 API·화면 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/withdrawal-web-guide.md)에 정리했습니다.

### 모의 출금 자동 전송

기존 앱을 정상 종료한 뒤 `WITHDRAWAL_SIMULATOR_ENABLED=true ./dev/start.sh`로 시작합니다. 시작 스크립트가 SIM 규칙·작업자 주체·청산 계정을 등록한 뒤 작업자를 켭니다. 기본값은 false입니다. 관리자 승인된 SIM 출금이 자동 처리됩니다. Java 모의 지갑의 별도 DB 커밋으로 접수를 보존하며 3초 뒤 조회에서 확정합니다. 실제 HTTP·블록체인 연결이 아닙니다. 실행 순서·상태·복구 방법은 문서 저장소의 `development/withdrawal-transfer-guide.md`를 참고합니다.

### 모의 입금 수집

기존 앱 종료 후 `DEPOSIT_SIMULATOR_ENABLED=true ./dev/start.sh`로 시작합니다. 모의 규칙·SYSTEM·청산 계정과 구매자 TQUOTE/SIM 주소 `sim-demo-buyer`를 준비하며 자동 입금은 만들지 않습니다. 기본값은 false입니다. 고객 조회에는 `deposits:read` scope가 필요하며 기존 Keycloak realm은 별도 설정 후 새 토큰을 받아야 합니다. 문서 저장소 `development/deposit-collection-guide.md`에 관찰값 등록·확인 횟수 변경·무효화 실습을 설명했습니다.

입출금 일괄 점검은 관리자 메뉴에서 별도로 요청합니다. `TRANSFER_RECONCILIATION_ENABLED=true ./dev/start.sh`로 작업자를 켭니다. 기본 비활성이므로 요청만 저장하면 대기 상태로 남을 수 있습니다. 기존 서버를 정상 종료한 뒤 시작하세요. 상태·원장 수취 계정 설정은 기존 모의 입출금 실행 안내를 따릅니다.

## 고객 거래 화면

고객 화면은 https://localhost:18443/trade 입니다. 기존 개발 Keycloak에는 `python3 dev/customer_web_setup.py`를 한 번 실행해 고객용 클라이언트를 추가한 뒤 `./dev/start.sh`로 시작합니다. 설정 도구는 로컬 인증 서버를 잠시 재시작하고 임시 관리자를 제거합니다. 새 환경에는 prepare.py가 클라이언트를 포함합니다. 계정은 buyer/seller이며 비밀번호는 Git 제외 파일 dev/runtime/access.json에 있습니다.

시세는 2초 자동 조회입니다. 로그인하면 지정가 주문·취소·잔고·최근 30일 주문 내역을 사용할 수 있습니다. 토큰 만료 시 다시 로그인합니다. `python3 dev/customer_web_smoke.py`는 합성 계정으로 주문·부분 체결·취소를 남기는 기능 확인 명령입니다. `node dev/test_customer_trade.mjs`는 요청 번호 보존과 금액 문자열 처리를 확인합니다.

## 실제 Bitcoin Core regtest 연결

고객 입출금의 Bitcoin 주소 화면은 `https://localhost:18443/trade/bitcoin`입니다.
[설치·실행·검증 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/bitcoin-regtest-guide.md)에 따라 공식 노드를 시작한 뒤
`BITCOIN_REGTEST_ENABLED=true`, `BITCOIN_RPC_COOKIE_FILE`을 지정해 `./dev/start.sh`를 실행합니다.
기존 개발 realm에는 `python3 dev/customer_web_setup.py`로 deposits:write 권한을 추가하고 다시 로그인합니다.

- `python3 dev/bitcoin_regtest.py start|status|stop`: 전용 로컬 노드 관리.
- `python3 dev/bitcoin_smoke.py`: 격리 DB와 실제 노드의 주소 발급·롤백 복구·온체인 수신.
- `python3 dev/customer_bitcoin_smoke.py`: 실행 중인 개발 앱의 로그인·CSRF·주소 화면 연결.

개인키·인증 쿠키·체인 데이터는 Git에서 제외한 dev/runtime 안에만 보관합니다.
regtest 입금 자동 반영은 `BITCOIN_DEPOSIT_COLLECTOR_ENABLED=true`로 켭니다. 기본 3회 블록 확인 후 RBTC 잔고·원장에 반영합니다. 실제 regtest 출금은 아래 옵션으로 사용할 수 있습니다.
입금 검증은 `python3 dev/bitcoin_deposit_smoke.py`, 실행 중인 앱의 고객 잔고 연결 확인은 `python3 dev/customer_bitcoin_deposit_smoke.py`입니다.
[입금 수집 안내](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/bitcoin-deposit-collection-guide.md)를 참고하세요.

### 실제 Bitcoin regtest 출금

`BITCOIN_REGTEST_ENABLED=true`, `BITCOIN_WITHDRAWAL_ENABLED=true`, `BITCOIN_RPC_COOKIE_FILE`을 지정하고 `./dev/start.sh`로 실행합니다. 입금 자동 반영은 `BITCOIN_DEPOSIT_COLLECTOR_ENABLED=true`입니다. `/trade/transfers`에서 RBTC와 bcrt1 주소(메모 없음)를 입력하고 기존 관리자 출금 승인 후 3블록을 생성하면 확정됩니다. 기존 실행 앱은 정상 종료 후 재시작하세요.

`python3 dev/bitcoin_withdrawal_smoke.py`는 별도 노드·수취 지갑·DB에서 저장 실패 시 미전파, 재시작·응답 유실 후 동일 거래 전파, 정확한 수취 금액과 단일 정산, 기존 SIM 출금을 검증합니다. 서명본은 전파 가능한 데이터이므로 로그로 출력하지 않습니다. 한 노드 지갑은 한 Titan DB에서만 사용하고 별도 수동 출금을 병행하지 않습니다. 채굴 비용은 확정 시 별도 비용 원장에 기록됩니다. 정기 지갑 대사·이력·경보는 아래 설정으로 제공합니다. 운영 지갑 보안과 확정 후 체인 재구성 감시는 남아 있습니다.

출금 작업자에는 활성 `NETWORK_FEE_EXPENSE` 계정인 `BITCOIN_EXPENSE_ACCOUNT_ID`도 필요합니다. `dev/start.sh`가 로컬 전용 비용 계정을 준비하고 설정합니다. 관리자 출금 상세에서 비용과 기록 여부를 확인할 수 있으며 기존 입출금 대사에 비용 원장 검사도 포함됩니다.

### Bitcoin 지갑 잔고 대사

관리자 `/admin/reconciliation/bitcoin-wallet`에서 실제 노드 총액과 내부 청산 잔고를 비교합니다. `RECONCILIATION_READ` 권한과 regtest 연결이 필요합니다. 원장 밖 초기 자금·채굴 보상은 증빙 확인 후 관리자 시작 자금 화면에 기록합니다. 화면 기록이 없을 때만 기존 `BITCOIN_OPENING_WALLET_BALANCE`를 사용합니다. 기본값은 미설정이며 기존 차액을 자동 채택하지 않습니다. 미확정 업무나 수집 지연이 있으면 판정을 보류합니다.

`python3 dev/bitcoin_wallet_check_smoke.py`는 기존 데모와 분리된 노드·채굴 지갑·DB에서 1 RBTC 입금 후 일치와 DB 차액 탐지를 검증합니다. 전체 지갑 총액에는 미성숙 보상도 포함되므로 출금 가능액과 구분하세요. 정기 이력·경보는 아래 설정으로 활성화합니다.

`python3 dev/bitcoin_wallet_check_web_smoke.py`는 로컬 합성 관리자의 실제 OIDC 로그인·HTML 표시와 고객 토큰의 관리자 접근 차단을 읽기 전용으로 확인합니다. 초기 자금 미설정은 정상적인 BASELINE_REQUIRED 표시이며 앱 오류가 아닙니다.

### 지갑 정기 점검과 이력

`BITCOIN_WALLET_CHECK_ENABLED=true`로 켭니다. 기본 간격은 300초이며 `BITCOIN_WALLET_CHECK_INTERVAL_SECONDS`로 30~86400초를 지정합니다. 노드 연결 설정을 함께 유지해야 합니다. `/admin/reconciliation/bitcoin-wallet/history`에서 50건씩 조회합니다. 경보 큐 저장과 외부 발송은 별개이며 실제 발송에는 기존 alerts 설정이 필요합니다.

불일치·검토 필요는 새 문제 상태일 때, 조회 실패는 연속 3회일 때 경보를 등록합니다. 처리 중·기준액 미설정은 이력만 남깁니다. 같은 문제는 정상 MATCH를 확인하기 전까지 중복 등록하지 않되 문제 종류가 바뀌면 새 경보가 됩니다. 점검 ID가 경보 sourceId와 루트 UUID로 이어지고 전송 시도는 각각 새 UUID를 사용합니다.

`bitcoin_wallet_check_smoke.py`는 정기 저장·롤백·재시작 중복 방지·커서 조회·시험 HTTP 경보 추적도 검증합니다. `bitcoin_wallet_check_web_smoke.py`는 정기 작업이 활성화되어 첫 이력이 저장될 때까지 최대 20초 기다린 뒤 관리자 이력 화면을 확인합니다.

### 거래 엔진 시간 보기

새 버전으로 앱을 시작한 뒤 관리자 로그인 → `https://localhost:18443/admin/engine/timings`를 엽니다. 주문 조회 권한이 필요합니다. 큐 대기·거래 서비스·매칭 계산·실행 전체를 구분하며 단위는 ms입니다. [측정 범위와 기준 실행](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/latency-measurement.md)을 먼저 읽으세요.

### 선택형 Redis 공개 시세 캐시

`./dev/services.sh --profile redis up -d --wait redis`로 Redis 8.2.3을 시작하고 앱 실행 환경에 `MARKET_REDIS_ENABLED=true`를 넣습니다. 포트는 localhost:16379입니다. 기본값 false는 기존 내부 캐시입니다. `./dev/services.sh stop redis`로 종료합니다. [설치·장애 시 동작](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/redis-market-cache.md). 격리 검증은 `python3 dev/redis/verify.py`입니다.

### 선택형 Kafka 확정 결과 전달

`./dev/kafka/start.sh`로 Kafka 4.1.1과 기본 topic을 준비하고 앱 실행 환경에 `KAFKA_ENABLED=true`를 넣습니다. 주소는 localhost:19092이며 기본 옵션 false입니다. `./dev/services.sh stop kafka`로 브로커만 정지합니다. `KAFKA_WORKER_ENABLED=false`는 대기를 기록하되 작업자를 자동 실행하지 않는 점검 옵션입니다. [설치·중복·실패 설명](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/kafka-order-results.md). 격리 검증은 `python3 dev/kafka/verify.py`입니다.


담당/대기 엔진의 별도 실습은 [HA 안내](ha/README.md)를 따릅니다. 기존 HTTPS 앱을 변경하지 않습니다.

## 모의 B2B 파트너 연결

8단계 API·관리자·HTTPS 결과 통지는 [파트너 실습 안내](partner/README.md)를 따릅니다.
기본값은 비활성입니다. 전용 임시 DB 검증과 직접 실행하는 수신기·호출 도구를 제공합니다.


## T+0 파트너 정산 실습

회사 잔고 예약부터 관리자 승인·HTTPS 모의 지급·부분 지급·응답 유실 복구·대사까지는 [정산 실행 안내](settlement/README.md)를 따릅니다.
실제 자산 송금 없이 임시 DB로 먼저 확인할 수 있습니다.

### On-Off Ramp 모의 금융 연결

고정 견적 → 공급자 예약 → 외부 자금 확인 → 교환 → 지급/환불 → 대사를 지원합니다. 기본 비활성화이며 실제 은행·운영 코인 연결이 아닙니다. [실행 안내](ramp/README.md).

### 증설·데이터 증가 점검

관리자 `/admin/capacity`에서 실제 DB 통계와 가정 계산을 구분합니다. [계산 입력·검증 실행](scale/README.md).

- [VASP 모의 심사 검증](compliance/README.md): 별도 DB에서 승인·보류·관리자 권한 확인.

- [출금 허용 주소·OTP](withdrawal-security/README.md): 로컬 암호화 키 준비, 고객 화면, 전용 DB 검증.

## 로컬 HTTPS 인증서 만료 시 갱신

앱을 정상 종료한 뒤 Git 제외 경로 안에 `dev/runtime/certs`를 접근 권한을 제한하여 백업합니다. 기존 `localhost.key`를 유지한 채 다음 명령으로 인증서를 갱신합니다.

```sh
openssl req -x509 -new -key dev/runtime/certs/localhost.key -days 30 -out dev/runtime/certs/localhost.crt -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1'
```

기존 `trust.p12`는 백업 위치로 옮기고 `JAVA_HOME`을 JDK25로 설정한 상태에서 `./dev/prepare.sh`를 실행합니다. 새 인증서로 `server.p12`와 `trust.p12`를 생성합니다. `./dev/services.sh restart keycloak` 후 `./dev/start.sh`로 앱을 켭니다. 기존 DB·인증 계정·OTP 암호화 키는 삭제하지 않습니다. 브라우저의 로컬 인증서 신뢰 확인은 사용자가 직접 처리합니다.


## 대용량 조회 DB 선택

`full`에는 읽기 복제본·고객 이력 샤드 2대와 백그라운드 유지 관리가 포함됩니다. `--with data`로 별도 선택할 수 있습니다. 포트는 55440/55441/55442이며, 실행·복구·보관 방법은 [대용량 안내](data/README.md)를 보세요. full은 Docker 가용 메모리 14GiB 이상을 요구합니다.
