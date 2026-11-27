#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 \
  < db/operations/analyze_partition_parents.sql
./dev/services.sh exec -T postgres psql -U titan_demo -d titan_demo -v ON_ERROR_STOP=1 \
  < dev/postgres/observe.sql
