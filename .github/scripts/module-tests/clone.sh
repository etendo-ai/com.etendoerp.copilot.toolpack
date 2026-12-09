#!/usr/bin/env bash
set -euo pipefail

OWNER="${OWNER:?}"
REPO="${REPO:?}"
COMMIT_BRANCH="${COMMIT_BRANCH:?}"
MODULE_MAIN_BRANCH="${MODULE_MAIN_BRANCH:-}"
COPILOT_CORE_MODULE="com.etendoerp.copilot"
CLASSIC_DIR="etendo_core"

case "$COMMIT_BRANCH" in
  *-Y[0-9][0-9]) CORE_BRANCH="main" ;;
  develop*|feature/*|epic/*) CORE_BRANCH="develop" ;;
  *) CORE_BRANCH="main" ;;
esac

candidates() {
  local seen=" "
  for b in "$COMMIT_BRANCH" "$CORE_BRANCH" "$@" develop main master; do
    [ -n "$b" ] || continue
    case "$seen" in *" $b "*) continue ;; esac
    seen="$seen$b "
    printf '%s\n' "$b"
  done
}

clone_first_existing() {
  local url="$1" dir="$2" label="$3"; shift 3
  local b
  while read -r b; do
    if git ls-remote --exit-code --heads "$url" "$b" >/dev/null 2>&1; then
      git clone -q --depth 1 --branch "$b" "$url" "$dir"
      echo "$label: $b"
      printf '%s\t%s\t%s\n' "$label" "$b" "$(git -C "$dir" rev-parse --short HEAD)" >> stack.tsv
      return 0
    fi
  done < <(candidates "$@")
  echo "::error::$label: no candidate branch found in $url"
  return 1
}

: > stack.tsv
if [ "${CLONE_CORE:-true}" = "true" ]; then
  clone_first_existing "https://github.com/${OWNER}/${CLASSIC_DIR}.git" "$CLASSIC_DIR" "Etendo Core"
fi
mkdir -p "$CLASSIC_DIR/modules"

if [ "$REPO" != "$COPILOT_CORE_MODULE" ]; then
  clone_first_existing "https://github.com/${OWNER}/${COPILOT_CORE_MODULE}.git" \
    "$CLASSIC_DIR/modules/$COPILOT_CORE_MODULE" "$COPILOT_CORE_MODULE" "$MODULE_MAIN_BRANCH"
fi

EXTRA_FILE="${MODULE_DIR:?}/jenkinsExtraModules.txt"
if [ "${CLONE_EXTRAS:-true}" = "true" ] && [ -f "$EXTRA_FILE" ]; then
  tr ',' '\n' < "$EXTRA_FILE" | sed '/^[[:space:]]*$/d' | while read -r url; do
    url="$(printf '%s' "$url" | tr -d '[:space:]' | sed -E 's#^git@github.com:#https://github.com/#')"
    pkg="$(basename "$url" .git)"
    [ -d "$CLASSIC_DIR/modules/$pkg" ] && continue
    clone_first_existing "$url" "$CLASSIC_DIR/modules/$pkg" "$pkg" "$MODULE_MAIN_BRANCH"
  done
fi

column -t -s $'\t' stack.tsv
