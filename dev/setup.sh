#!/usr/bin/env bash
# 새 Mac 준비. 전역 셸 설정, 기존 데이터, 비밀번호는 변경하지 않습니다.
set -euo pipefail
cd "$(dirname "$0")/.."
install=false
start=false
ide=false
plan=false
profile=full
usage() {
  cat <<'HELP'
새 Mac에서 Titan 시작하기
  ./dev/setup.sh --plan                     설치/실행 순서만 보기
  ./dev/setup.sh --install --start          없는 필수 도구 설치 후 전체 시작
  ./dev/setup.sh --install --ide --start    IntelliJ도 설치
  ./dev/setup.sh --start --profile base     가벼운 기본 구성 시작
  ./dev/setup.sh                            설치 상태 확인 (변경 없음)

자동 설치는 macOS 대상입니다. OS 설치 승인과 Docker 최초 실행 안내는 직접 완료하세요.
전체 구성은 Docker 엔진 메모리 14GiB 이상 필요합니다. 처음 사용 안내: dev/START-HERE.md
HELP
}
while [ $# -gt 0 ]; do
  case "$1" in
    --install) install=true ;;
    --start) start=true ;;
    --ide) ide=true ;;
    --plan) plan=true ;;
    --profile)
      [ $# -ge 2 ] || { usage; exit 2; }
      profile="$2"; shift
      case "$profile" in base|full) ;; *) usage; exit 2 ;; esac ;;
    --help|-h) usage; exit 0 ;;
    *) usage; exit 2 ;;
  esac
  shift
done
if $ide && ! $install; then echo '--ide는 --install과 함께 사용하세요.'; exit 2; fi
if $plan; then
  usage
  printf '\n계획: Homebrew → Git/Python/OpenSSL/curl → JDK 25 → Docker Desktop → 선택 IntelliJ\n'
  printf '이후: Docker 준비 확인 → env.sh doctor → 선택한 %s 구성 시작\n' "$profile"
  exit 0
fi
if [ "$(uname -s)" != Darwin ]; then
  echo '자동 도구 설치는 현재 macOS만 지원합니다. Windows/Linux 설치 완료로 처리하지 않습니다.' >&2
  echo 'dev/START-HERE.md의 운영체제 범위를 확인하세요.' >&2
  exit 2
fi
# Finder/새 터미널에서도 설치된 도구를 이 프로세스에서만 찾습니다.
for directory in /usr/local/bin /opt/homebrew/bin "$HOME/.docker/bin" /Applications/Docker.app/Contents/Resources/bin; do
  if [ -d "$directory" ]; then export PATH="$directory:$PATH"; fi
done
if $install; then
  if ! command -v brew >/dev/null; then
    installer=$(mktemp "${TMPDIR:-/tmp}/titan-homebrew.XXXXXX")
    trap 'rm -f "$installer"' EXIT
    echo 'Homebrew 공식 설치 프로그램을 실행합니다. 요청되는 OS 승인/비밀번호는 터미널에 직접 입력하세요.'
    curl --fail --location --proto '=https' --tlsv1.2 \
      https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh --output "$installer"
    /bin/bash "$installer"
    for directory in /usr/local/bin /opt/homebrew/bin; do
      if [ -x "$directory/brew" ]; then export PATH="$directory:$PATH"; fi
    done
  fi
  command -v brew >/dev/null || { echo 'Homebrew 설치를 완료한 뒤 같은 명령을 다시 실행하세요.'; exit 1; }
  for formula in git python@3.13 openssl@3 curl; do
    if ! brew list --versions "$formula" >/dev/null 2>&1; then brew install "$formula"; fi
  done
  if ! /usr/libexec/java_home -v 25 >/dev/null 2>&1; then
    brew install --cask temurin@25
  fi
  if [ ! -d /Applications/Docker.app ] && [ ! -d "$HOME/Applications/Docker.app" ]; then
    brew install --cask docker-desktop
  fi
  if $ide && [ ! -d '/Applications/IntelliJ IDEA.app' ] && [ ! -d "$HOME/Applications/IntelliJ IDEA.app" ]; then
    brew install --cask intellij-idea
  fi
  # 이 실행에만 Homebrew 경로를 반영합니다. .zshrc 등은 수정하지 않습니다.
  brew_prefix=$(brew --prefix)
  export PATH="$brew_prefix/opt/python@3.13/libexec/bin:$brew_prefix/opt/openssl@3/bin:$brew_prefix/bin:$PATH"
fi
for directory in /usr/local/opt/openssl@3/bin /opt/homebrew/opt/openssl@3/bin /usr/local/opt/python@3.13/libexec/bin /opt/homebrew/opt/python@3.13/libexec/bin; do
  if [ -d "$directory" ]; then export PATH="$directory:$PATH"; fi
done
for executable in python3 git openssl curl docker; do
  command -v "$executable" >/dev/null || { echo "$executable 없음: ./dev/setup.sh --install 실행 후 재시도하세요."; exit 1; }
done
docker_ready() {
  python3 - <<'CHECK_DOCKER'
import subprocess
import sys
try:
    result = subprocess.run(["docker", "info"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5)
    sys.exit(result.returncode)
except (OSError, subprocess.TimeoutExpired):
    sys.exit(1)
CHECK_DOCKER
}
if $install || $start; then
  if ! docker_ready; then
    open -a Docker
    echo 'Docker Desktop 창에서 최초 안내를 완료하세요. 최대 2분 동안 엔진 준비를 확인합니다.'
    deadline=$((SECONDS + 120))
    while [ "$SECONDS" -lt "$deadline" ]; do
      if docker_ready; then break; fi
      sleep 5
    done
  fi
fi
./dev/env.sh doctor --profile "$profile"
if $start; then
  exec ./dev/env.sh up --profile "$profile"
fi
printf '\n준비 확인 완료. 시작: ./dev/env.sh up --profile %s\n' "$profile"
