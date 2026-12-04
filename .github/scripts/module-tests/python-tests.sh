#!/usr/bin/env bash
set -euo pipefail

REPO="${REPO:?}"
COPILOT_CORE_MODULE="com.etendoerp.copilot"
MODULES="$GITHUB_WORKSPACE/etendo_core/modules"
CORE_DIR="$MODULES/$COPILOT_CORE_MODULE"
VENV="${RUNNER_TEMP:?}/copilot-venv"

if [ "$REPO" = "$COPILOT_CORE_MODULE" ]; then
  SOURCES="../tools,../copilot"
elif [ -d "$MODULES/$REPO/tools" ]; then
  SOURCES="../../$REPO/tools"
else
  SOURCES=""
fi
echo "Coverage sources: ${SOURCES:-none}"

cd "$CORE_DIR"
uv venv -q "$VENV"
. "$VENV/bin/activate"
chmod a+x ./doToolSymLinks.sh
./doToolSymLinks.sh --no-local-setup
uv pip install -q --link-mode=copy -r requirements.txt
python local_setup.py

if [ "$(printf '%s' "${LANGCHAIN_TRACING_V2:-false}" | tr '[:upper:]' '[:lower:]')" = "false" ]; then
  sed -i 's/@unit//g' tests/*.py || true
fi

cd tests
pylint -E copilot --fail-on E
if [ -n "$SOURCES" ]; then
  coverage run --source="$SOURCES" -m pytest
  coverage xml -o coverage.xml
else
  coverage run -m pytest
fi
