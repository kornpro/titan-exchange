#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# 최초 설치 후 새 터미널에서도 프로젝트 도구를 찾습니다. 전역 PATH는 바꾸지 않습니다.
for directory in /usr/local/bin /opt/homebrew/bin "$HOME/.docker/bin" /Applications/Docker.app/Contents/Resources/bin /usr/local/opt/openssl@3/bin /opt/homebrew/opt/openssl@3/bin /usr/local/opt/python@3.13/libexec/bin /opt/homebrew/opt/python@3.13/libexec/bin; do
  if [ -d "$directory" ]; then export PATH="$directory:$PATH"; fi
done
command -v python3 >/dev/null || { echo 'Python 3가 필요합니다. dev/README.md를 확인하세요.'; exit 1; }
exec python3 dev/environment.py "$@"
