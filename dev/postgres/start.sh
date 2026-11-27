#!/usr/bin/env bash
set -euo pipefail
# 하나의 설정 파일을 로컬 실행과 전후 성능 비교에 함께 사용합니다.
if [ -d /titan-cold ]; then
  install -d -o postgres -g postgres -m 700 /titan-cold/history
fi
set --
while IFS= read -r setting || [[ -n "$setting" ]]; do
  [[ -z "$setting" || "$setting" == \#* ]] && continue
  set -- "$@" -c "$setting"
done < /titan-postgres/settings.conf
exec /usr/local/bin/docker-entrypoint.sh postgres "$@"
