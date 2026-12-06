#!/usr/bin/env bash
# Start the AIWorker frontend dev server (Vite, port 5173).
# Working directory must be the repo root; logs go to ./logs.
# Toolchain: Node.js must be on PATH (node >= 20).
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
UI_DIR="$ROOT_DIR/aiworker-ui"
if ! command -v node >/dev/null 2>&1; then
  echo "node must be on PATH (Node.js 20+)" >&2
  exit 1
fi
if [ ! -d "$UI_DIR/node_modules" ]; then
  echo "aiworker-ui/node_modules missing; run a package install first" >&2
  exit 1
fi
cd "$UI_DIR" || exit 1
mkdir -p "$ROOT_DIR/logs"
node ./node_modules/vite/bin/vite.js > "$ROOT_DIR/logs/frontend-console.log" 2>&1 &
echo "frontend pid=$!"