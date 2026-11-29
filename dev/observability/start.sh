#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
./dev/prepare-app-log.sh
if [ ! -f dev/runtime/app.log ]; then
  echo '먼저 ./dev/start.sh로 개발 거래 서버를 실행하세요.'
  exit 1
fi
# 스키마를 등록하기 전에는 수집기를 처음 시작하지 않습니다.
./dev/observability/services.sh up -d --wait elasticsearch kibana
python3 dev/observability/setup.py
mkdir -p dev/runtime/jwks-logs dev/runtime/analytics-logs
# 설정 파일 변경도 반영하고, registry와 디스크 큐는 기존 volume에 보존합니다.
./dev/observability/services.sh up -d --wait --force-recreate logstash
./dev/observability/services.sh up -d --force-recreate filebeat
printf '\n로컬 Kibana: http://localhost:15601/app/discover\n데이터 보기: Titan 로컬 거래 로그\n검증: python3 dev/observability/verify.py\n'
