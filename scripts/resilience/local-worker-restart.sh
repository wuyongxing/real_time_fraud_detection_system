#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

MVN_CMD="${MVN_CMD:-./mvnw}"
JAR="$ROOT_DIR/fraud-service/target/fraud-service-1.0.0.jar"

if [[ "${SKIP_BUILD:-false}" != "true" || ! -f "$JAR" ]]; then
  "$MVN_CMD" -B -pl fraud-service -am package -DskipTests
fi

"$ROOT_DIR/scripts/local-aws-up.sh" --reset

set -a
. "$ROOT_DIR/.local/env.sh"
set +a
export API_ENABLED=true
export WORKER_ENABLED=true

PYTHON_BIN="${PYTHON_BIN:-}"
if [[ -z "$PYTHON_BIN" ]]; then
  if [[ -x "$ROOT_DIR/.tools/venv/bin/python" ]]; then
    PYTHON_BIN="$ROOT_DIR/.tools/venv/bin/python"
  else
    PYTHON_BIN="python3"
  fi
fi

"$PYTHON_BIN" "$ROOT_DIR/scripts/resilience/local_worker_restart.py" "$@"
