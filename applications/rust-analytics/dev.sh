#!/usr/bin/env bash
# Standalone launcher. It never starts/stops the exchange or other Compose projects.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"
COMPOSE=(docker compose --project-directory "$ROOT" -f "$ROOT/compose.yaml")
TOOLS=titan-rust-analytics-tools:local

help() {
  cat <<'EOF'
Usage: ./dev.sh COMMAND [--keep-awake for up/restart on macOS]
  backup DIR  Stop/copy/verify Rust data, then restore previous running state
  verify-backup DIR  Check all saved files and SQLite without Docker
  restore BACKUP NEW_DIR  Restore into a new folder and verify using an isolated API
  doctor    Check Docker, Compose and available resources
  setup     Build Rust toolchain image, locked binaries and runtime image
  up        Prepare missing image, start detached services, verify sample report
  stop      Stop only this application's services; retain local files
  restart   Stop and start this application
  status    Show this application's containers
  logs      Follow bounded Docker logs (Ctrl-C does not stop services)
  verify    Check two executors and exact sample report totals
  generate NAME ROWS FORMAT  Generate split CSV/Parquet input (default: generated-large 1000000 parquet)
  verify-jobs  Verify durable jobs and generated data
  test      Run Rust tests, formatting and reusable-module example build
  reuse     Run the independent, non-exchange SQL example
  cargo ... Run Cargo inside the isolated Linux toolchain container
EOF
}
check() {
  command -v docker >/dev/null || { echo 'Install Docker Desktop (Mac) or Docker Engine + Compose (Linux), then rerun.' >&2; exit 1; }
  docker info >/dev/null 2>&1 || { echo 'Start Docker and wait until its engine is ready.' >&2; exit 1; }
  docker compose version >/dev/null
}
cargo_run() {
  docker run --rm --init --cpus=2 --memory=6g \
    -v "$ROOT:/workspace" -v titan-rust-cargo:/usr/local/cargo/registry \
    -v titan-rust-build:/build "$TOOLS" cargo "$@"
}
setup() {
  bash scripts/bootstrap.sh
  check
  mkdir -p .runtime/bin
  docker build -t "$TOOLS" -f Dockerfile.tools .
  # Lockfile is checked in. Dependency upgrades must be deliberate.
  cargo_run build --locked --workspace --bins --examples
  docker run --rm -v "$ROOT/.runtime/bin:/out" -v titan-rust-build:/build "$TOOLS" \
    sh -ec 'cp /build/debug/analytics-api /build/debug/scheduler /build/debug/executor /build/debug/sample-generator /build/debug/examples/reuse /out/'
  docker build -t titan-rust-analytics:local .
}
verify() {
  "${COMPOSE[@]}" exec -T api curl --max-time 5 -fsS http://scheduler:50050/api/executors > .runtime/executors.json
  python3 scripts/verify.py --executors .runtime/executors.json
  "${COMPOSE[@]}" exec -T api curl --max-time 130 -fsS -H 'Content-Type: application/json' \
    -d '{"dataset":"demo"}' http://localhost:18080/v1/reports/market-summary > .runtime/report.json
  # Python is used only by this assertion script, not the service/runtime.
  python3 scripts/verify.py .runtime/report.json
}
# Reject invalid flags before starting or stopping any service.
if [[ "${1:-}" == up || "${1:-}" == restart ]]; then
  [[ $# -le 2 && ( -z "${2:-}" || "${2:-}" == --keep-awake ) ]] || { echo 'Expected up/restart [--keep-awake]'; exit 2; }
  if [[ "${2:-}" == --keep-awake && "$(uname -s)" != Darwin ]]; then
    echo '--keep-awake is supported only on macOS'; exit 2
  fi
fi
case "${1:-help}" in
  help|--help|-h) help ;;
  backup|verify-backup|restore) python3 scripts/backup.py "$@" ;;
  doctor) check; docker info --format 'Docker memory: {{.MemTotal}} bytes; CPUs: {{.NCPU}}'; "${COMPOSE[@]}" config --quiet; echo 'Runtime limit: 6 GiB total; build limit: 6 GiB / 2 CPUs. Host port defaults to 18080.' ;;
  setup) setup ;;
  up)
    # Any failed startup releases our optional guard, but never removes data.
    trap 'code=$?; if [[ $code -ne 0 ]]; then python3 scripts/keep_awake.py stop || true; fi' EXIT
    bash scripts/bootstrap.sh
    check
    command -v python3 >/dev/null || { echo 'Install Python 3 for verification.' >&2; exit 1; }
    if ! docker image inspect titan-rust-analytics:local >/dev/null 2>&1; then setup; fi
    mkdir -p .runtime
    "${COMPOSE[@]}" up -d --wait --wait-timeout 180
    if [[ "${2:-}" == --keep-awake ]]; then
      python3 scripts/keep_awake.py start
    else
      python3 scripts/keep_awake.py stop
    fi
    ready=0
    for i in $(seq 1 60); do
      if "${COMPOSE[@]}" exec -T api curl --max-time 5 -fsS http://scheduler:50050/api/executors > .runtime/executors.json && python3 scripts/verify.py --executors .runtime/executors.json; then ready=1; break; fi
      sleep 2
    done
    [ "$ready" = 1 ] || { echo 'Executors did not register. Run ./dev.sh logs.' >&2; exit 1; }
    verify
    echo "API: http://localhost:${ANALYTICS_PORT:-18080}; stop: ./dev.sh stop"
    ;;
  stop) python3 scripts/keep_awake.py stop; check; "${COMPOSE[@]}" down --timeout 30 ;;
  restart) "$0" stop; shift; "$0" up "$@" ;;
  status)
    python3 scripts/keep_awake.py status
    check
    "${COMPOSE[@]}" ps -a
    for service in executor-1 executor-2; do
      id=$("${COMPOSE[@]}" ps -a -q "$service")
      if [[ -n "$id" ]]; then
        docker inspect "$id" --format '{{.Name}} restarts={{.RestartCount}} state={{.State.Status}} exit={{.State.ExitCode}} oom={{.State.OOMKilled}} finished={{.State.FinishedAt}}'
      fi
    done
    mkdir -p .runtime
    "${COMPOSE[@]}" exec -T api curl --max-time 5 -fsS http://scheduler:50050/api/executors > .runtime/executors.json
    python3 scripts/verify.py --executors .runtime/executors.json
    ;;
  logs) check; "${COMPOSE[@]}" logs --tail 100 -f ;;
  verify) check; mkdir -p .runtime; verify ;;
  test) python3 -m unittest discover -s scripts -p 'test_backup.py'; python3 -m unittest discover -s scripts -p 'test_executor_health.py'; check; cargo_run fmt --all -- --check; cargo_run test --locked --workspace; cargo_run build --locked -p compute-ballista --example reuse ;;
  generate)
    check
    name="${2:-generated-large}"
    [[ "$name" =~ ^generated-[a-zA-Z0-9_-]+$ ]] || { echo 'Use a dataset name beginning with generated-'; exit 2; }
    docker run --rm --init --cpus=1 --memory=1g --user "$(id -u):$(id -g)" -v "$ROOT/data:/out" titan-rust-analytics:local sample-generator "/out/$name" "${3:-1000000}" "${4:-parquet}"
    ;;
  verify-jobs) check; python3 scripts/verify_jobs.py ;;
  reuse) check; "${COMPOSE[@]}" exec -T api /usr/local/bin/reuse ;;
  cargo) check; shift; cargo_run "$@" ;;
  *) help; exit 2 ;;
esac
