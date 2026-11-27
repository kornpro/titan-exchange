#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANALYTICS_PASSWORD:?Set ANALYTICS_PASSWORD}"
./dev/kafka/start.sh
docker compose -f dev/analytics/compose.yml up -d --wait
for suffix in events metrics rejected; do
  ./dev/services.sh exec -T kafka /opt/kafka/bin/kafka-topics.sh \
    --bootstrap-server kafka:19093 --create --if-not-exists \
    --topic "titan-analytics-v1.$suffix" --partitions 3 --replication-factor 1 \
    --config retention.ms=604800000
 done
./gradlew :analytics-example:installDist
modules/analytics-example/build/install/analytics-example/bin/analytics-example init
if [ "${TITAN_MANAGED_ENVIRONMENT:-false}" = true ]; then
  printf '%s\n' '분석 저장소 준비 완료. 통합 실행기가 streams와 sink를 이어서 시작합니다.'
else
  printf '%s\n' '저장소 준비 완료. streams와 sink를 별도 터미널에서 실행하세요. dev/analytics/README.md 참고.'
fi
