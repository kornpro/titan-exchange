#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
umask 077
python3 dev/prepare.py
mkdir -p dev/runtime/certs
if [ ! -f dev/runtime/certs/localhost.crt ]; then
  openssl req -x509 -newkey rsa:3072 -nodes -days 30 \
    -keyout dev/runtime/certs/localhost.key -out dev/runtime/certs/localhost.crt \
    -subj '/CN=localhost' -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1' >/dev/null 2>&1
fi
if ! openssl x509 -checkend 0 -noout -in dev/runtime/certs/localhost.crt >/dev/null; then
  echo '개발 인증서가 만료됐습니다. dev/README.md의 인증서 갱신 절차를 확인하세요.'
  exit 1
fi
openssl pkcs12 -export -in dev/runtime/certs/localhost.crt -inkey dev/runtime/certs/localhost.key \
  -out dev/runtime/certs/server.p12 -name localhost -passout pass:local-demo-only
if [ ! -f dev/runtime/certs/trust.p12 ]; then
  "$JAVA_HOME/bin/keytool" -importcert -noprompt -alias demo-localhost \
    -file dev/runtime/certs/localhost.crt -keystore dev/runtime/certs/trust.p12 \
    -storetype PKCS12 -storepass local-demo-only
fi
# Keycloak 컨테이너만 읽을 수 있도록 인증서 디렉터리만 공유합니다.
chmod 755 dev/runtime/certs
chmod 644 dev/runtime/certs/localhost.crt dev/runtime/certs/localhost.key dev/runtime/titan-demo-realm.json
