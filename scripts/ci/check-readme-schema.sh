#!/usr/bin/env bash
# README.md states the Room schema version ("schema v32"). A version bump that
# forgets it leaves the README wrong, so every mention must equal the highest
# schema exported to app/schemas/. Usage, from anywhere in the repo:
# bash scripts/ci/check-readme-schema.sh
set -euo pipefail
cd "$(dirname "$0")/../.."

latest=$(find app/schemas -name '[0-9]*.json' -exec basename {} .json \; | sort -n | tail -1)
if [ -z "$latest" ]; then
  echo "check-readme-schema: no exported schema under app/schemas/" >&2
  exit 1
fi
mentions=$({ grep -oi 'schema v[0-9]\+' README.md || true; } | sed 's/^[Ss][Cc][Hh][Ee][Mm][Aa] [Vv]//' | sort -u)
if [ -z "$mentions" ]; then
  echo "check-readme-schema: README.md names no schema version (expected v$latest)" >&2
  exit 1
fi
status=0
for version in $mentions; do
  if [ "$version" != "$latest" ]; then
    echo "check-readme-schema: README.md says schema v$version; app/schemas/ is at v$latest" >&2
    grep -ni "schema v$version" README.md >&2
    status=1
  fi
done
[ "$status" -eq 0 ] && echo "check-readme-schema: README.md matches schema v$latest"
exit "$status"
