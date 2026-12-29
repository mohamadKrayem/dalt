#!/usr/bin/env bash
# Prints the CHANGELOG section of one version. Fails if it is missing or empty.
set -euo pipefail
version="${1:?usage: release-notes.sh <version>}"
notes=$(awk -v heading="## $version" '
  $0 == heading { inside = 1; next }
  /^## / { inside = 0 }
  inside
' "$(dirname "$0")/../CHANGELOG.md")
if [ -z "${notes//[[:space:]]/}" ]; then
  echo "CHANGELOG.md has no section \"## $version\"" >&2
  exit 1
fi
printf '%s\n' "$notes"
