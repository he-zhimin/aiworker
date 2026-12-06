#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ROOT_WIN="$(cygpath -m "$ROOT_DIR")"
DB_FILE="${1:-}"
JAR="${AIWORKER_JAR:-$ROOT_DIR/aiworker-server/target/aiworker-server-2.1.0-SNAPSHOT.jar}"
H2_JAR="${H2_JAR:-$HOME/.m2/repository/com/h2database/h2/2.3.232/h2-2.3.232.jar}"
JAVA_BIN="${AIWORKER_JAVA_HOME:-${JAVA_HOME:-}}/bin/java"

if [ -z "$DB_FILE" ] || [ ! -f "$DB_FILE" ]; then
  echo "Usage: $0 /path/to/legacy-recovery/aiworker.mv.db" >&2
  exit 1
fi
case "$DB_FILE" in
  *legacy-recovery*) ;;
  *) echo "Refusing: the copy must be inside a directory named *legacy-recovery*" >&2; exit 1 ;;
esac
if [ ! -x "$JAVA_BIN" ] || [ ! -f "$H2_JAR" ] || [ ! -f "$JAR" ]; then
  echo "JDK 21, H2 driver, or backend JAR not found" >&2
  exit 1
fi

DB_FILE="$(cd "$(dirname "$DB_FILE")" && pwd)/$(basename "$DB_FILE")"
DB_BASE="${DB_FILE%.mv.db}"
DB_URL="jdbc:h2:file:$(cygpath -m "$DB_BASE");MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;IFEXISTS=TRUE"
WORK_DIR="$ROOT_DIR/tmp/legacy-recovery/flyway-$$"
WORK_WIN="$(cygpath -m "$WORK_DIR")"
mkdir -p "$WORK_DIR/lib"
unzip -j -o "$JAR" 'BOOT-INF/lib/*' -d "$WORK_DIR/lib" >/dev/null

"$JAVA_BIN" -Dfile.encoding=UTF-8 -cp "$H2_JAR" org.h2.tools.Shell \
  -url "$DB_URL" -user sa -password '' \
  -sql "RUNSCRIPT FROM '$(cygpath -m "$ROOT_DIR/db/recovery/2026-12-04-legacy-schema-upgrade.sql")'"

"$JAVA_BIN" -Dfile.encoding=UTF-8 \
  --class-path "$ROOT_WIN/aiworker-server/target/classes;$WORK_WIN/lib/*" \
  "$ROOT_WIN/db/recovery/LegacyFlywayMigration.java" \
  "$DB_URL" "$ROOT_WIN/aiworker-server/src/main/resources/db/migration/h2"

printf 'Migrated copy: %s\nTemporary Flyway libraries: %s\n' "$DB_FILE" "$WORK_DIR"
