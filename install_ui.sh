#!/usr/bin/env bash
# Install frontend dependencies for aiworker-ui.
# Works from any clone: the UI directory is resolved relative to this script.
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR/aiworker-ui"
rc=0
pnpm install || rc=$?
echo "=== PNPM INSTALL EXIT: $rc ==="
exit "$rc"
