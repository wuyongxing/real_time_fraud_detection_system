#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

MVN_CMD="${MVN_CMD:-./mvnw}"
JAVA_CMD="${JAVA_CMD:-java}"
API_PORT="${API_PORT:-8080}"
WORKER_PORT="${WORKER_PORT:-8081}"

"$ROOT_DIR/scripts/local-aws-up.sh" --reset

if [[ "${SKIP_BUILD:-false}" != "true" ]]; then
  "$MVN_CMD" -B -pl fraud-service -am package -DskipTests
fi

JAR="$ROOT_DIR/fraud-service/target/fraud-service-1.0.0.jar"
if [[ ! -f "$JAR" ]]; then
  echo "Build does not contain $JAR" >&2
  exit 1
fi

set -a
. "$ROOT_DIR/.local/env.sh"
set +a

API_ENABLED=true WORKER_ENABLED=false SERVER_PORT="$API_PORT" \
  "$JAVA_CMD" -jar "$JAR" >"$ROOT_DIR/.local/load-api.log" 2>&1 &
API_PID=$!
API_ENABLED=false WORKER_ENABLED=true SERVER_PORT="$WORKER_PORT" \
  "$JAVA_CMD" -jar "$JAR" >"$ROOT_DIR/.local/load-worker.log" 2>&1 &
WORKER_PID=$!

cleanup() {
  kill -TERM "$API_PID" "$WORKER_PID" 2>/dev/null || true
  wait "$API_PID" "$WORKER_PID" 2>/dev/null || true
}
trap cleanup EXIT

wait_for_health() {
  local name="$1"
  local port="$2"
  for _ in $(seq 1 90); do
    if curl -fsS --max-time 2 "http://127.0.0.1:${port}/actuator/health/readiness" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "$name did not become ready. See .local/load-*.log." >&2
  return 1
}

wait_for_health api "$API_PORT"
wait_for_health worker "$WORKER_PORT"

PYTHON_BIN="${PYTHON_BIN:-}"
if [[ -z "$PYTHON_BIN" ]]; then
  if [[ -x "$ROOT_DIR/.tools/venv/bin/python" ]]; then
    PYTHON_BIN="$ROOT_DIR/.tools/venv/bin/python"
  else
    PYTHON_BIN="python3"
  fi
fi

API_BASE_URL="http://127.0.0.1:${API_PORT}" "$PYTHON_BIN" "$ROOT_DIR/scripts/local/load_test.py" "$@"
