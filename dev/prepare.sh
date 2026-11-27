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
  # 기존 개인키는 보존하고 만료 인증서만 갱신합니다.
  mkdir -p dev/runtime/certs/archive
  cp dev/runtime/certs/localhost.crt "dev/runtime/certs/archive/localhost-$(date +%s).crt"
  openssl req -x509 -key dev/runtime/certs/localhost.key -days 365 \
    -out dev/runtime/certs/localhost.next.crt -subj '/CN=localhost' \
    -addext 'subjectAltName=DNS:localhost,IP:127.0.0.1'
  mv dev/runtime/certs/localhost.next.crt dev/runtime/certs/localhost.crt
  echo '만료된 로컬 인증서를 갱신했습니다. 브라우저의 개발 인증서 신뢰를 다시 확인하세요.'
fi
openssl pkcs12 -export -in dev/runtime/certs/localhost.crt -inkey dev/runtime/certs/localhost.key \
  -out dev/runtime/certs/server.p12 -name localhost -passout pass:local-demo-only
# 인증서와 truststore가 서로 다른 경우도 자동으로 맞춥니다.
trust_temp=$(mktemp -d dev/runtime/certs/trust.XXXXXX)
trap 'rm -rf "$trust_temp"' EXIT
"$JAVA_HOME/bin/keytool" -importcert -noprompt -alias demo-localhost \
    -file dev/runtime/certs/localhost.crt -keystore "$trust_temp/trust.p12" \
    -storetype PKCS12 -storepass local-demo-only
mv "$trust_temp/trust.p12" dev/runtime/certs/trust.p12
# label 변경으로 Compose가 갱신된 인증서를 사용하는 인증 서버를 재생성합니다.
printf 'DEMO_CERT_SHA256=%s\n' "$(openssl x509 -in dev/runtime/certs/localhost.crt -noout -fingerprint -sha256 | cut -d= -f2)" >>dev/runtime/compose.env
# Keycloak 컨테이너만 읽을 수 있도록 인증서 디렉터리만 공유합니다.
chmod 755 dev/runtime/certs
chmod 644 dev/runtime/certs/localhost.crt dev/runtime/certs/localhost.key dev/runtime/titan-demo-realm.json
