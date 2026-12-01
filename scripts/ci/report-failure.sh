#!/usr/bin/env bash
# Keeps one open issue per red workflow so a red run reaches the owner
# (audit 2026-11-30 plan P0-6): a red run comments its URL on the open issue
# titled $TITLE, or opens that issue; a green run comments and closes it.
# Writes nothing but the run URL. Run by the report-failure job of
# build.yml (push to main), contract.yml and device-matrix.yml (schedule).
# Env: TITLE, RUN_URL, FAILED (true|false), GH_TOKEN, GH_REPO.
set -euo pipefail

# --search matches words, so the exact title is checked again here.
NUMBER=$(gh issue list --state open --search "in:title \"$TITLE\"" --json number,title \
  --jq 'map(select(.title == env.TITLE)) | .[0].number // empty')

if [ "$FAILED" = true ]; then
  if [ -n "$NUMBER" ]; then
    gh issue comment "$NUMBER" --body "Red again: $RUN_URL"
  else
    gh issue create --title "$TITLE" --body "Red run: $RUN_URL"
  fi
elif [ -n "$NUMBER" ]; then
  gh issue comment "$NUMBER" --body "Green again: $RUN_URL"
  gh issue close "$NUMBER"
fi
