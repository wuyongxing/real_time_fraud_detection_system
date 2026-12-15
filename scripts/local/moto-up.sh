#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT_DIR"

mkdir -p .local
PORT="${MOTO_PORT:-5000}"
ENDPOINT="http://127.0.0.1:${PORT}"
BIN="${MOTO_SERVER_BIN:-}"

if [[ -z "$BIN" ]]; then
  if command -v moto_server >/dev/null 2>&1; then
    BIN="$(command -v moto_server)"
  elif [[ -x "$ROOT_DIR/.tools/venv/bin/moto_server" ]]; then
    BIN="$ROOT_DIR/.tools/venv/bin/moto_server"
  else
    echo "moto_server was not found." >&2
    echo "Install the development requirements first: pip install -r requirements-dev.txt" >&2
    exit 1
  fi
fi

if curl -fsS --max-time 2 "$ENDPOINT/moto-api/" >/dev/null 2>&1; then
  echo "Moto is already listening on $ENDPOINT"
  exit 0
fi

nohup "$BIN" -H 127.0.0.1 -p "$PORT" >"$ROOT_DIR/.local/moto.log" 2>&1 &
echo $! >"$ROOT_DIR/.local/moto.pid"

for _ in $(seq 1 60); do
  if curl -fsS --max-time 2 "$ENDPOINT/moto-api/" >/dev/null 2>&1; then
    echo "Moto is listening on $ENDPOINT"
    exit 0
  fi
  sleep 0.5
done

echo "Moto did not become ready in time. See .local/moto.log." >&2
exit 1
