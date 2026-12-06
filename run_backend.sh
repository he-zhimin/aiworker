#!/usr/bin/env bash
# Start the AIWorker backend JAR (Spring Boot, port 18088).
# Working directory must be the repo root: the backend writes ./logs and ./data (H2).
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
# H2 resolves relative file paths against the process working directory.
# Pin the default so launching the same JAR elsewhere cannot select another DB.
if [ -z "${AIWORKER_DB_URL:-}" ]; then
  DB_DIR_WIN="$(cygpath -m "$ROOT_DIR/data")"
  export AIWORKER_DB_URL="jdbc:h2:file:$DB_DIR_WIN/aiworker;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE"
fi
"$JAVA_HOME/bin/java" -jar "$JAR" > logs/backend-console.log 2>&1 &
echo "backend pid=$!"