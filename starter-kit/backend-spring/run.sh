#!/bin/sh
set -eu
cd "$(dirname "$0")"
exec ./gradlew :sample-app:bootRun "$@"
