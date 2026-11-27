#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
command -v python3 >/dev/null || { echo 'Python 3가 필요합니다. dev/README.md를 확인하세요.'; exit 1; }
exec python3 dev/environment.py "$@"
