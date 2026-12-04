#!/usr/bin/env bash
set -uo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
MODULE_DIR="${MODULE_DIR:?}"
failed=0

if grep -rF --exclude-dir={.git,pipelines} --include='*.java' 'org.apache.commons.lang.' "$MODULE_DIR"; then
  echo "::error::'org.apache.commons.lang' is used in ${REPO:-the module}. Replace it with 'org.apache.commons.lang3'."
  failed=1
fi

for check in check_duplicate_constraints check_orphaned_triggers; do
  out="$(PGPASSWORD="${BBDD_SYSTEMPASS:?}" psql -h localhost -U "${BBDD_SYSTEMUSER:?}" -d "${BBDD_SID:?}" -t -A -F '|' -f "$HERE/$check.sql" | cut -d '|' -f1)"
  if [ -n "$out" ]; then
    echo "::error::$check found rows:"
    printf '%s\n' "$out"
    failed=1
  fi
done

exit "$failed"
