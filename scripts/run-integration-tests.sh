#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

"$ROOT_DIR/scripts/local-aws-up.sh" --reset

# Integration tests start the worker and API in one Spring context.
set -a
. "$ROOT_DIR/.local/env.sh"
set +a
export API_ENABLED=true
export WORKER_ENABLED=true

MVN_CMD="${MVN_CMD:-./mvnw}"
"$MVN_CMD" -B -Pintegration verify
