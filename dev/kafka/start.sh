#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
./dev/services.sh --profile kafka up -d --wait kafka
./dev/services.sh exec -T kafka /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server kafka:19093 --create --if-not-exists \
  --topic titan.order-results.v1 --partitions 1 --replication-factor 1 \
  --config retention.ms=604800000 --config retention.bytes=268435456
