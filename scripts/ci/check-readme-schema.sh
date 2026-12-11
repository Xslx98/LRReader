#!/usr/bin/env bash
# README.md and README.en.md state the Room schema version ("schema vNN"). A version bump that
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
status=0
for readme in README.md README.en.md; do
  mentions=$({ grep -oi 'schema v[0-9]\+' "$readme" || true; } | sed 's/^[Ss][Cc][Hh][Ee][Mm][Aa] [Vv]//' | sort -u)
  if [ -z "$mentions" ]; then
    echo "check-readme-schema: $readme names no schema version (expected v$latest)" >&2
    status=1
    continue
  fi
  for version in $mentions; do
    if [ "$version" != "$latest" ]; then
      echo "check-readme-schema: $readme says schema v$version; app/schemas/ is at v$latest" >&2
      grep -ni "schema v$version" "$readme" >&2
      status=1
    fi
  done
done
[ "$status" -eq 0 ] && echo "check-readme-schema: README.md and README.en.md match schema v$latest"
exit "$status"
