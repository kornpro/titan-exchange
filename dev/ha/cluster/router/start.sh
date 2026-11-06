#!/bin/sh
set -eu
haproxy -W -db -f /config/haproxy.cfg &
proxy=$!
keepalived --dont-fork --log-console --use-file=/config/keepalived.conf &
monitor=$!
trap 'kill "$proxy" "$monitor" 2>/dev/null || true; wait || true' EXIT TERM INT
# 둘 중 하나가 죽으면 컨테이너 전체를 내려 VIP를 반환합니다.
while kill -0 "$proxy" 2>/dev/null && kill -0 "$monitor" 2>/dev/null; do sleep 1; done
exit 1
