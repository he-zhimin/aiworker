#!/usr/bin/env bash
# Build the AIWorker backend JAR with JDK 21.
# Toolchain: export JAVA_HOME (or AIWORKER_JAVA_HOME) to a JDK 21 install.
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA_HOME="${AIWORKER_JAVA_HOME:-${JAVA_HOME:-}}"
if [ -z "$JAVA_HOME" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  echo "JAVA_HOME must point at a JDK 21 install (export JAVA_HOME=/path/to/jdk-21)" >&2
  exit 1
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
cd "$ROOT_DIR"
rc=0
mvn -DskipTests -pl aiworker-server -am clean package || rc=$?
echo "=== BUILD EXIT: $rc ==="
ls -la aiworker-server/target/*.jar 2>/dev/null || true
exit "$rc"