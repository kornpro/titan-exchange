#!/usr/bin/env bash
# Install host prerequisites only when explicitly invoked through setup/up.
set -euo pipefail
if [ "$(uname -s)" = Darwin ]; then
  for prefix in /opt/homebrew/bin /usr/local/bin; do
    if [ -x "$prefix/brew" ]; then export PATH="$prefix:$PATH"; break; fi
  done
  if ! command -v docker >/dev/null || ! command -v python3 >/dev/null; then
    if ! command -v brew >/dev/null; then
      echo 'Installing Homebrew using its official installer; macOS may request administrator approval.'
      installer="$(mktemp)"
      trap 'rm -f "$installer"' EXIT
      curl --fail --show-error --location --max-time 120 https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh -o "$installer"
      /bin/bash "$installer"
      rm -f "$installer"
      trap - EXIT
      if [ -x /opt/homebrew/bin/brew ]; then
        export PATH="/opt/homebrew/bin:$PATH"
      elif [ -x /usr/local/bin/brew ]; then
        export PATH="/usr/local/bin:$PATH"
      fi
      command -v brew >/dev/null || { echo 'Finish the Homebrew prerequisites shown above and rerun.' >&2; exit 1; }
    fi
    command -v python3 >/dev/null || brew install python
    command -v docker >/dev/null || brew install --cask docker
  fi
  if ! docker info >/dev/null 2>&1; then
    open -a Docker
    echo 'Waiting for Docker Desktop. On first use, finish its macOS permission/setup dialogs.'
    for i in $(seq 1 90); do
      if docker info >/dev/null 2>&1; then break; fi
      sleep 2
    done
  fi
else
  command -v docker >/dev/null || { echo 'Install Docker Engine and Compose v2 for your Linux distribution first.' >&2; exit 1; }
  command -v python3 >/dev/null || { echo 'Install Python 3 with your OS package manager first.' >&2; exit 1; }
fi
docker info >/dev/null 2>&1 || { echo 'Docker is not ready. Start it, then rerun.' >&2; exit 1; }
docker compose version >/dev/null
