#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./dev/prepare-app-log.sh
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
# 최초 준비 범위: 시작 연도의 1월부터 5개 연도 전체(60개월).
# 과거 자료 복원 시 PARTITION_START_YEAR로 기준 연도를 지정할 수 있습니다.
partition_year=${PARTITION_START_YEAR:-$(date -u +%Y)}
if [[ ! "$partition_year" =~ ^[0-9]{4}$ ]] || (( 10#$partition_year < 1900 || 10#$partition_year > 9994 )); then
  echo "PARTITION_START_YEAR는 1900~9994 사이의 네 자리 연도여야 합니다." >&2
  exit 1
fi
month="${partition_year}-01-01"
# 다른 실행의 포트를 사용 중이면 기존 프로세스를 건드리지 않고 종료합니다.
python3 - <<'CHECK_PORTS'
import socket
for port in (18443,18445):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1",port))
CHECK_PORTS
./dev/prepare.sh
./dev/services.sh up -d --wait
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 \
  -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements' >/dev/null
for attempt in {1..120}; do
  if curl --silent --fail --cacert dev/runtime/certs/localhost.crt \
    https://localhost:18444/realms/titan-demo/.well-known/openid-configuration >/dev/null; then break; fi
  if [ "$attempt" = 120 ]; then echo 'Keycloak did not become ready.'; exit 1; fi
  sleep 1
done
./gradlew bootJar --no-daemon
source dev/runtime/app.env
# 선택형 주소 보안: 암호화 키는 재시작/prepare 시에도 보존합니다.
if [ -f dev/runtime/withdrawal-security.env ]; then source dev/runtime/withdrawal-security.env; fi
# 이 프로세스에만 인증서를 신뢰합니다. OS/JDK의 전역 인증서 저장소는 변경하지 않습니다.
java_demo=("$JAVA_HOME/bin/java" "-Djavax.net.ssl.trustStore=$PWD/dev/runtime/certs/trust.p12" "-Djavax.net.ssl.trustStorePassword=local-demo-only" -jar build/libs/titan-exchange-0.1.0-SNAPSHOT.jar)
app_pid=''
receiver_pid=''
cleanup() {
  if [ -n "$app_pid" ]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [ -n "$receiver_pid" ]; then kill "$receiver_pid" 2>/dev/null || true; wait "$receiver_pid" 2>/dev/null || true; fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM
wait_app() {
  local wait_group="${1:-readiness}"
  for attempt in {1..90}; do
    kill -0 "$app_pid" 2>/dev/null || { echo 'Application failed. Check dev/runtime/app.log'; exit 1; }
    if curl --silent --fail --cacert dev/runtime/certs/localhost.crt "https://localhost:18443/actuator/health/$wait_group" >/dev/null; then return; fi
    sleep 1
  done
  echo 'Application did not become ready.'; exit 1
}
# Flyway가 먼저 실행된 뒤, 엔진을 시작하기 전에 개발 데이터를 등록합니다.
SPRING_FLYWAY_ENABLED=true REFERENCE_AUDIT_ENABLED=false BITCOIN_WALLET_CHECK_ENABLED=false BITCOIN_WITHDRAWAL_ENABLED=false BITCOIN_DEPOSIT_COLLECTOR_ENABLED=false TRANSFER_RECONCILIATION_ENABLED=false DEPOSIT_SIMULATOR_ENABLED=false WITHDRAWAL_SIMULATOR_ENABLED=false RECONCILIATION_ENABLED=false ADMIN_ENABLED=false CUSTOMER_WEB_ENABLED=false CUSTOMER_API_ENABLED=false TRADING_ENGINE_ENABLED=false OUTBOX_ENABLED=false \
  "${java_demo[@]}" >>dev/runtime/app.log 2>&1 &
app_pid=$!
wait_app liveness
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 \
  -v start_month="$month" -v month_count=60 <db/operations/create_partitions.sql >/dev/null
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo <dev/seed.sql
./dev/services.sh exec -T -e PGOPTIONS='-c statement_timeout=10000 -c lock_timeout=3000' \
  postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 <dev/opening-ledger.sql
# 통합 실행기에서 선택한 구성에 따라 수집을 켜거나 끕니다.
# 예전 실행 방식은 이 변수를 주지 않으므로 기존 스위치를 유지합니다.
if [ "${TITAN_CAPTURE_ANALYTICS:-}" = true ]; then
  ./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 <dev/analytics/capture-on.sql
elif [ "${TITAN_CAPTURE_ANALYTICS:-}" = false ]; then
  ./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 <dev/analytics/capture-off.sql
fi
if [ "${WITHDRAWAL_SIMULATOR_ENABLED:-false}" = true ] || [ "${DEPOSIT_SIMULATOR_ENABLED:-false}" = true ] || [ "${BITCOIN_WITHDRAWAL_ENABLED:-false}" = true ]; then
  ./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo <dev/withdrawal-rules.sql
  export DEPOSIT_SYSTEM_ACTOR_ID=00000000-0000-0000-0000-00000000005a
  export WITHDRAWAL_SYSTEM_ACTOR_ID=00000000-0000-0000-0000-00000000005a
  export TRANSFER_CLEARING_ACCOUNT_ID=00000000-0000-0000-0000-000000000050
fi
if [ "${DEPOSIT_SIMULATOR_ENABLED:-false}" = true ]; then
  ./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo <dev/deposit-rules.sql
fi
if [ "${BITCOIN_REGTEST_ENABLED:-false}" = true ]; then
  ./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 <dev/bitcoin-regtest.sql
  export BITCOIN_EXPENSE_ACCOUNT_ID=00000000-0000-0000-0000-00000000005c
  export BITCOIN_DEPOSIT_SYSTEM_ACTOR_ID=00000000-0000-0000-0000-00000000005b
  export TRANSFER_CLEARING_ACCOUNT_ID=00000000-0000-0000-0000-000000000050
fi
kill "$app_pid"
wait "$app_pid" || true
app_pid=''
python3 dev/postgres/application_role.py
source dev/runtime/postgres-app.env
if [ "${TITAN_LARGE_DATA_ENABLED:-false}" = true ]; then
  python3 dev/data/control.py prepare
  source dev/runtime/data/app.env
fi
export SPRING_FLYWAY_ENABLED=false
python3 dev/receiver.py >>dev/runtime/receiver.log 2>&1 &
receiver_pid=$!
RECONCILIATION_ENABLED=${RECONCILIATION_ENABLED:-true} "${java_demo[@]}" >>dev/runtime/app.log 2>&1 &
app_pid=$!
wait_app
kill -0 "$receiver_pid"
if [ -n "${TITAN_READY_FILE:-}" ]; then
  touch "$TITAN_READY_FILE"
fi
printf '\n개발 환경 준비 완료: https://localhost:18443/trade (고객 거래)\n관리자: https://localhost:18443/admin\n실습: python3 dev/smoke.py\n'
if [ "${TITAN_MANAGED_ENVIRONMENT:-false}" = true ]; then
  printf '종료: ./dev/env.sh stop --profile full\n'
else
  printf '직접 실행 종료: Ctrl+C (DB·인증 서버 종료는 dev/services.sh stop)\n'
fi
wait "$app_pid"
