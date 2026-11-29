#!/usr/bin/env bash
# 로그 전용 디렉터리만 Docker에 공유하고, 기존 경로는 계속 사용할 수 있게 합니다.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p dev/runtime/app-logs
legacy=dev/runtime/app.log
target=dev/runtime/app-logs/app.log
if [ -L "$legacy" ]; then
  [ "$(readlink "$legacy")" = app-logs/app.log ] || { echo 'app.log 링크 경로를 확인하세요.' >&2; exit 1; }
elif [ -e "$legacy" ]; then
  [ ! -e "$target" ] || { echo '두 app.log 파일이 모두 있습니다. 로그를 보존한 뒤 경로를 정리하세요.' >&2; exit 1; }
  mv "$legacy" "$target"
  ln -s app-logs/app.log "$legacy"
else
  ln -s app-logs/app.log "$legacy"
fi
touch "$target"
