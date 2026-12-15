#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [[ -x "$ROOT_DIR/.tools/venv/bin/moto_server" ]]; then
  export MOTO_SERVER_BIN="${MOTO_SERVER_BIN:-$ROOT_DIR/.tools/venv/bin/moto_server}"
fi
if [[ -x "$ROOT_DIR/.tools/venv/bin/python" ]]; then
  export PYTHON_BIN="${PYTHON_BIN:-$ROOT_DIR/.tools/venv/bin/python}"
else
  export PYTHON_BIN="${PYTHON_BIN:-python3}"
fi

"$ROOT_DIR/scripts/local/moto-up.sh"
"$PYTHON_BIN" "$ROOT_DIR/scripts/local/provision_local_aws.py" "$@"

echo
echo "Local AWS resources are ready."
echo "Load them into the current shell with:"
echo "  source .local/env.sh"
