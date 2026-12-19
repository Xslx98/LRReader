#!/usr/bin/env bash
# Runtime smoke of the minified release APK on a running emulator/device:
# install, cold start, rotate, background and foreground again, then — against
# the mock LANraragi in scripts/ci/mock_lrr.py — connect, open the list, a
# detail page and the reader, turn 20 pages, open the reader's settings
# dialog and slider menu, rotate inside the reader, come back, queue a
# download and see it finish, visit History and Settings from the drawer,
# check that reading progress reached the mock, and run the pattern-lock
# journey; fail on any crash of the app process. Unit tests run the debug build only, and R8 keep-rule
# mistakes (a stripped serializer, a reflectively created class) crash only
# the release build: v1.15.1 shipped a launch crash with green CI, and the
# first-screen-only smoke never reached the reader (audit 2026-10-13).
# Usage: smoke-release.sh <apk>
# Env: PYTHON (default python3) runs the mock server and the UI driver.
set -euo pipefail
cd "$(dirname "$0")/../.."

APK="${1:?usage: smoke-release.sh <apk>}"
PKG="com.lanraragi.reader"
LAUNCHER="$PKG/$PKG.ui.splash.SplashActivity"
PYTHON="${PYTHON:-python3}"
# The mock is reached from the device through `adb reverse`: works on any
# emulator or device, independent of the emulator NAT (10.0.2.2).
MOCK_PORT=3939
MOCK_URL="http://127.0.0.1:$MOCK_PORT"
PAGE_TURNS=20

ui() { $PYTHON scripts/ci/smoke_ui.py "$@"; }

adb wait-for-device
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install -r "$APK"
# The first download asks for POST_NOTIFICATIONS (API 33+); the system
# dialog would sit over the screens the smoke drives next. Older images
# (the weekly device matrix's API 28) have no such permission to grant.
if [ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 33 ]; then
  adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
fi
# The reader hides the system bars. Some images (the device matrix's API 36)
# then show a one-time "Viewing full screen" prompt over the reader, which
# swallows the taps that open its menu. Mark that prompt as already seen.
adb shell settings put secure immersive_mode_confirmations confirmed
adb logcat -c

# The device's seconds since boot. It only grows: a smaller value later
# means the emulator rebooted and took the app's state with it.
uptime_s() {
  local up
  up=$(adb shell cat /proc/uptime 2>/dev/null | tr -d '\r') || return 1
  up=${up%%.*}
  [ -n "$up" ] && printf '%s' "$up"
}
LAST_UPTIME=$(uptime_s)

# adb_ok: the transport is back (within 60 s), the device has booted, and it
# is still the same boot.
adb_ok() {
  timeout 60 adb wait-for-device || return 1
  [ "$(adb get-state 2>/dev/null | tr -d '\r')" = device ] || return 1
  [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] || return 1
  local up
  up=$(uptime_s) || return 1
  [ "$up" -ge "$LAST_UPTIME" ] || return 1
  LAST_UPTIME=$up
}

# Crash lines in the logcat. Fails, instead of reporting none, when adb
# cannot read the log.
crashed() {
  local log
  log=$(adb logcat -d -b crash,main) || return 1
  grep -E "FATAL EXCEPTION|Process: $PKG|ANR in $PKG" <<<"$log" || true
}
# The app's pid, empty when it is not running; fails when adb cannot ask.
# pidof exits 1 for no such process, as adb does for a lost transport, so
# the marker echoed after it tells the two apart.
app_pid() {
  local out
  out=$(adb shell "pidof $PKG; echo adb-ok" 2>/dev/null | tr -d '\r') || true
  case "$out" in
    *adb-ok) printf '%s' "${out%adb-ok}" | tr -d ' \n' ;;
    *) return 1 ;;
  esac
}
# check STEP [SLEEP]: after STEP the app has not crashed and still runs. The
# API 36 emulator sometimes drops the adb transport while it keeps running
# (#207): then reconnect once and look again; the step is not repeated. A
# device that does not come back, or comes back rebooted, fails the smoke.
check() {
  local step="$1"
  sleep "${2:-8}"
  local found pid
  if ! found=$(crashed) || ! pid=$(app_pid); then
    echo "::warning::release smoke: adb transport dropped after '$step'"
    adb reconnect offline >/dev/null 2>&1 || true
    if ! adb_ok || ! found=$(crashed) || ! pid=$(app_pid); then
      echo "::error::release smoke: emulator lost after '$step'"
      adb devices -l || true
      exit 1
    fi
  fi
  if [ -n "$found" ]; then
    echo "::error::release smoke: crash after '$step'"
    adb logcat -d -b crash,main | grep -A40 -E "FATAL EXCEPTION|ANR in $PKG" | head -80
    exit 1
  fi
  if [ -z "$pid" ]; then
    echo "::error::release smoke: $PKG is not running after '$step'"
    adb logcat -d | tail -80
    exit 1
  fi
  echo "OK: $step"
}

adb shell am start -W -n "$LAUNCHER"
check "cold start" 15
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
check "rotate to landscape"
adb shell settings put system user_rotation 0
check "rotate back"
adb shell input keyevent KEYCODE_HOME
sleep 3
adb shell am start -W -n "$LAUNCHER"
check "return from background"

# ---- Server flow: connect → list → detail → reader → back ----------------
# A leftover mock on the port would serve the app while this run's log stays
# empty (Python's HTTPServer sets SO_REUSEADDR, so the bind still succeeds).
if (exec 3<>"/dev/tcp/127.0.0.1/$MOCK_PORT") 2>/dev/null; then
  echo "::error::release smoke: port $MOCK_PORT is already in use on the host"
  exit 1
fi
MOCK_LOG=$(mktemp)
MOCK_PORT=$MOCK_PORT MOCK_BIG_PAGES=40 MOCK_CHAPTERS=1 MOCK_TRACK_PROGRESS=1 \
  $PYTHON -u scripts/ci/mock_lrr.py > "$MOCK_LOG" 2>&1 &
MOCK_PID=$!
trap 'kill $MOCK_PID 2>/dev/null || true; adb reverse --remove "tcp:$MOCK_PORT" >/dev/null 2>&1 || true' EXIT
adb reverse "tcp:$MOCK_PORT" "tcp:$MOCK_PORT" > /dev/null
sleep 2
if ! kill -0 "$MOCK_PID" 2>/dev/null; then
  echo "::error::release smoke: mock LANraragi did not start"
  cat "$MOCK_LOG"
  exit 1
fi

# A fresh install lands on the server-config scene.
ui connect "$PKG" "$MOCK_URL"
check "connect and list" 3

# The 40-page archive when the list shows titles, else the first card.
if ui has text "Mock Big Archive 1"; then
  ui tap text "Mock Big Archive 1"
else
  ui tap resource-id "$PKG:id/thumb_new"
fi
ui wait resource-id "$PKG:id/read" 30
check "detail page" 3

ui tap resource-id "$PKG:id/read"
check "reader open" 8

# The reader is a GL surface (nothing for uiautomator): turn pages by tapping
# the left edge, the "next" side of the default right-to-left direction.
read -r W H < <(adb shell wm size | tr -d '\r' | sed -nE 's/.*: ([0-9]+)x([0-9]+).*/\1 \2/p')
X=$((W / 10)); Y=$((H / 2))
for _ in $(seq 1 $PAGE_TURNS); do
  adb shell input tap "$X" "$Y"
  sleep 0.7
done
check "reader $PAGE_TURNS page turns" 5

# ---- Reader chrome and in-place rotation ---------------------------------
# Any tap in the centre column toggles the menu (top bar + slider); the
# settings dialog opens from the top bar. The menu auto-hides after 3 s, so
# tap the settings button as soon as it shows.
CX=$((W / 2))
adb shell input tap "$CX" $((H / 4))
ui tap resource-id "$PKG:id/reader_top_bar_settings" 10
ui wait resource-id "$PKG:id/reading_direction" 10
check "reader settings dialog" 2
adb shell input keyevent KEYCODE_BACK
check "reader settings dialog closed" 2
adb shell input tap "$CX" $((H * 3 / 4))
ui wait resource-id "$PKG:id/seek_bar_panel" 10
check "reader menu" 2
adb shell input tap "$CX" $((H * 3 / 4))
check "reader menu closed" 3
# The reader handles rotation in place (configChanges, PERF-02): the GL view
# re-lays out its pages instead of the activity being recreated.
adb shell settings put system user_rotation 1
check "reader rotate to landscape" 6
adb shell settings put system user_rotation 0
check "reader rotate back" 6

adb shell input keyevent KEYCODE_BACK
check "back from reader" 5

# The archive is not in the download list yet, so this queues it: the
# Downloads page below waits for it to finish.
ui tap resource-id "$PKG:id/download" 10
check "download queued" 3

# ---- Drawer destinations: Downloads, History, Settings -------------------
adb shell input keyevent KEYCODE_BACK
ui wait resource-id "$PKG:id/thumb_new" 15
check "back to the list" 2

# drawer_to NAV_ITEM_ID MARKER_ID LABEL: open the drawer, pick an item, wait
# for a view only that destination has, then come back to the list. Markers must
# show at any screen width: toolbar actions marked showAsAction="always" (CI's
# small emulator moves "ifRoom" ones into the overflow menu).
drawer_to() {
  ui tap resource-id "$PKG:id/search_menu" 10
  ui tap resource-id "$PKG:id/$1" 10
  ui wait resource-id "$2" 20
  check "$3" 3
  adb shell input keyevent KEYCODE_BACK
  ui wait resource-id "$PKG:id/thumb_new" 15
  check "back from $3" 2
}
# Downloads, with the download queued on the detail page: its row reaches
# "Done" only when the service fetched and stored every page (R8 keeps, the
# foreground service, storage), which a page that merely opens does not show.
ui tap resource-id "$PKG:id/search_menu" 10
ui tap resource-id "$PKG:id/nav_downloads" 10
ui wait resource-id "$PKG:id/action_start_all" 20
check "downloads page" 3
ui wait text "Done" 180
check "download finished" 2
adb shell input keyevent KEYCODE_BACK
ui wait resource-id "$PKG:id/thumb_new" 15
check "back from downloads page" 2
drawer_to nav_history "$PKG:id/action_clear_all" "history page"

# Settings is its own activity; its sub-screens are PreferenceFragments the
# framework instantiates by class name, the kind of path R8 keep rules break.
ui tap resource-id "$PKG:id/search_menu" 10
ui tap resource-id "$PKG:id/nav_settings" 10
ui wait resource-id "$PKG:id/settings" 20
check "settings page" 3
ui tap resource-id "android:id/title" 10
check "settings sub-screen" 3
adb shell input keyevent KEYCODE_BACK
check "back from settings sub-screen" 2
adb shell input keyevent KEYCODE_BACK
ui wait resource-id "$PKG:id/thumb_new" 15
check "back from settings" 2

PAGES_SERVED=$(grep -c "/page" "$MOCK_LOG" || true)
echo "mock served $PAGES_SERVED page requests"
if [ "$PAGES_SERVED" -lt 5 ]; then
  echo "::error::release smoke: the reader fetched only $PAGES_SERVED pages from the mock"
  tail -40 "$MOCK_LOG"
  exit 1
fi
# The page turns above must have reached the server as reading progress (the
# mock logs every request): a reader that shows pages but reports nothing
# passes every check before this one.
PROGRESS=$(grep -cE "PUT /api/archives/[0-9a-f]+/progress/([2-9]|[1-9][0-9]+) " "$MOCK_LOG" || true)
echo "mock received $PROGRESS reading-progress updates past page 1"
if [ "$PROGRESS" -lt 1 ]; then
  echo "::error::release smoke: no reading progress past page 1 reached the mock"
  grep -E "PUT |progress" "$MOCK_LOG" | tail -20
  exit 1
fi

# The pattern lock: set, lock by a trip to the background, a wrong pattern
# stays locked, the right one unlocks, clear (smoke_ui.py, journey `lock`).
ui widgets "$PKG" lock
check "pattern lock journey" 2
echo "release smoke passed"
