#!/usr/bin/env bash
# Start the AIWorker backend JAR (Spring Boot, port 18088).
# Working directory is the repo root for logs; the H2 DB URL is pinned explicitly
# to <repo>/aiworker-server/data so it always reads the real project database.
# Toolchain: export JAVA_HOME (or AIWORKER_JAVA_HOME) to a JDK 21 install.
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA_HOME="${AIWORKER_JAVA_HOME:-${JAVA_HOME:-}}"
if [ -z "$JAVA_HOME" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "JAVA_HOME must point at a JDK 21 install (export JAVA_HOME=/path/to/jdk-21)" >&2
  exit 1
fi
if [ -n "${AIWORKER_JAR:-}" ]; then
  JAR="$AIWORKER_JAR"
else
  # Resolve whatever version Maven produced instead of pinning a SNAPSHOT name.
  JAR="$(ls -1t "$ROOT_DIR"/aiworker-server/target/aiworker-server-*.jar 2>/dev/null | head -n 1 || true)"
fi
if [ -z "$JAR" ] || [ ! -f "$JAR" ]; then
  echo "Backend JAR not found under aiworker-server/target; build first or set AIWORKER_JAR." >&2
  exit 1
fi
cd "$ROOT_DIR" || exit 1
mkdir -p logs
# Portable node bootstrap: ACP / MCP agents are spawned as `npx ...` children
# of this JVM. A backend launched from a desktop/IDE shell may not carry the
# user's node PATH, and non-default install dirs are absent from
# ProcessPathHelper's candidate list, so npx would be unreachable and every
# delegation dies with "ACP process exited before responding". Resolve THIS
# machine's node dir dynamically and prepend it, so the fix follows node
# wherever it is installed -- nothing machine-specific is committed. Mirrors
# the Get-Command node logic in scripts/start.bat and dev.ps1.
NODE_BIN_DIR="$(dirname "$(command -v node 2>/dev/null || echo "")" 2>/dev/null)"
if [ -z "$NODE_BIN_DIR" ] || [ ! -d "$NODE_BIN_DIR" ]; then
  for _cand in /usr/local/bin /opt/homebrew/bin /usr/bin "$HOME/.local/share/pnpm"; do
    if [ -x "$_cand/node" ]; then NODE_BIN_DIR="$_cand"; break; fi
  done
fi
if [ -n "$NODE_BIN_DIR" ] && [ -d "$NODE_BIN_DIR" ]; then
  export PATH="$NODE_BIN_DIR:$PATH"
  echo "backend node dir prepended to PATH: $NODE_BIN_DIR"
fi
# H2 resolves relative file paths against the process working directory. Pin
# the default to aiworker-server/data (where existing data lives), NOT <repo>/data,
# so launching from any directory cannot silently select an empty DB.
if [ -z "${AIWORKER_DB_URL:-}" ]; then
  DB_DIR_WIN="$(cygpath -m "$ROOT_DIR/aiworker-server/data")"
  export AIWORKER_DB_URL="jdbc:h2:file:$DB_DIR_WIN/aiworker;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"
fi
"$JAVA_HOME/bin/java" -jar "$JAR" > logs/backend-console.log 2>&1 &
echo "backend pid=$!"