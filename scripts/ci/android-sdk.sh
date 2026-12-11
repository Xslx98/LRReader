# Sourced by the gate scripts that run Android SDK tools (apkanalyzer,
# dexdump). Prints the SDK directory: ANDROID_HOME, else ANDROID_SDK_ROOT,
# else the sdk.dir line of local.properties, the file Gradle itself reads.
# CI sets ANDROID_HOME; a local run (scripts/ci-check.sh) then needs no extra
# environment variable beyond what the Gradle build already uses.
android_sdk_dir() {
  local dir="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  local props
  props="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/local.properties"
  if [ -z "$dir" ] && [ -f "$props" ]; then
    # Properties escaping: "\:" is ":" and "\\" is "\". Windows separators
    # become "/" so the path also works in Git Bash globs.
    dir=$(sed -n 's/^sdk\.dir[[:space:]]*=[[:space:]]*//p' "$props" | tail -n1 \
      | tr -d '\r' | sed -e 's/[[:space:]]*$//' -e 's/\\:/:/g' -e 's/\\\\/\//g' -e 's/\\/\//g')
  fi
  printf '%s' "$dir"
}
