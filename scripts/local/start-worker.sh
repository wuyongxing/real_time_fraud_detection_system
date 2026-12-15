#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

if [[ ! -f .local/env.sh ]]; then
  echo "Run scripts/local-aws-up.sh first." >&2
  exit 1
fi

set -a
. .local/env.sh
set +a

export API_ENABLED=false
export WORKER_ENABLED=true
export SERVER_PORT="${SERVER_PORT:-8081}"

JAR="$ROOT_DIR/fraud-service/target/fraud-service-1.0.0.jar"
if [[ ! -f "$JAR" ]]; then
  echo "Build the service first: ./mvnw -pl fraud-service -am package -DskipTests" >&2
  exit 1
fi

exec "${JAVA_CMD:-java}" -jar "$JAR"
