#!/usr/bin/env bash
# Runs locally what CI's Build & Test job gates on, in the same order, so a
# push cannot go red on a check that was skipped here (local `detekt` is not
# CI's `detektMain`, and the DEX / schema / baseline checks are not Gradle
# tasks). Usage, from the repo root: bash scripts/ci-check.sh [base-ref]
# The base for the baseline check defaults to origin/main. The release build
# signs with local.properties (a worktree needs RELEASE_STORE_FILE).
# Env: PYTHON runs scripts/changelog.py (default: `uv run --no-project python`
# when uv is installed, else python3).
set -euo pipefail
cd "$(dirname "$0")/.."

BASE="${1:-origin/main}"
if [ -z "${PYTHON:-}" ]; then
  if command -v uv >/dev/null; then PYTHON="uv run --no-project python"; else PYTHON=python3; fi
fi
$PYTHON scripts/changelog.py --check
bash scripts/ci/check-readme-schema.sh
./gradlew app:assembleAppReleaseDebug app:testAppReleaseDebugUnitTest :framework:testDebugUnitTest \
  app:lintAppReleaseDebug :framework:lintDebug \
  detektMain :app:assembleAppReleaseRelease app:jacocoTestReport
bash scripts/ci/check-schemas.sh
bash scripts/ci/check-baselines.sh "$BASE"
bash scripts/ci/check-lint-crash-ids.sh
bash scripts/ci/check-apk-size.sh
bash scripts/ci/check-apk-profileable.sh
bash scripts/ci/check-baseline-profile.sh
bash scripts/ci/check-profile-classes.sh
bash scripts/ci/check-dex-logs.sh
bash scripts/ci/check-dex-retrace.sh
bash scripts/ci/check-dex-animators.sh
bash scripts/ci/check-runcatching.sh
bash scripts/ci/check-stateful-objects.sh
bash scripts/ci/check-coverage.sh
echo "ci-check: all gates passed"
