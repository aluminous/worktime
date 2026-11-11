#!/usr/bin/env bash
# Map benchmark on the emulator (method and results: docs/map-perf.md).
#
#   scripts/map-bench.sh [small|real|year]
#
# With a preset, first replaces the map data with that SyntheticWorld (DebugTriggerReceiver
# --es seed; refuses anywhere but an emulator). Then: cold-starts the app, opens the map
# (cold layout after a seed), runs the camera tour with gfxinfo reset before and read after,
# goes back and reopens the map (warm), and prints a summary.
#
# Env: ANDROID_SERIAL (default emulator-5554), PKG (default us.alumino.worktime.debug),
# TOUR_TIMEOUT seconds (default 900). Needs only adb, logcat and uiautomator, so it works
# for any build of the app id that includes the debug receiver, debuggable or not.
set -euo pipefail

export ANDROID_SERIAL="${ANDROID_SERIAL:-emulator-5554}"
PKG="${PKG:-us.alumino.worktime.debug}"
RECEIVER="$PKG/us.alumino.worktime.debug.DebugTriggerReceiver"
ACTIVITY="$PKG/us.alumino.worktime.ui.MainActivity"
TOUR_TIMEOUT="${TOUR_TIMEOUT:-900}"
PRESET="${1:-}"
ADB="$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")"

die() { echo "map-bench: $*" >&2; exit 1; }
adb() { "$ADB" "$@"; }

# The app's log messages so far (tag WorkTime), without the logcat prefix.
log() { adb logcat -d -s WorkTime | sed -n 's/.*WorkTime: //p'; }

# Waits up to $2 seconds for a log message matching the extended regex $1; prints the last
# match. Gives up early if the app crashed (crash buffer, cleared with the others by logcat -c).
wait_log() {
  local pattern="$1" timeout="$2" line="" crash=""
  for ((i = 0; i < timeout; i++)); do
    line="$(log | grep -E "$pattern" | tail -n 1 || true)"
    if [[ -n "$line" ]]; then echo "$line"; return 0; fi
    crash="$(adb logcat -d -b crash | grep -A1 -E "Process: $PKG" | sed -n 's/.*AndroidRuntime: //p' | tail -n 1 || true)"
    [[ -z "$crash" ]] || die "app crashed while waiting for '$pattern': $crash"
    sleep 1
  done
  die "timed out after ${timeout}s waiting for log '$pattern'"
}

# Taps the centre of the on-screen element whose content description is $1 (via a
# uiautomator dump, retried while the UI is busy).
tap_desc() {
  local bounds=""
  for ((i = 0; i < 10; i++)); do
    if adb shell uiautomator dump /sdcard/map-bench.xml >/dev/null 2>&1; then
      bounds="$(adb exec-out cat /sdcard/map-bench.xml | tr '>' '\n' | grep -F "content-desc=\"$1\"" | head -n 1 |
        sed -nE 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/p' || true)"
      [[ -n "$bounds" ]] && break
    fi
    sleep 1
  done
  [[ -n "$bounds" ]] || die "no element with content description '$1' on screen (first-run dialog? see docs/map-perf.md)"
  read -r l t r b <<<"$bounds"
  adb shell input tap $(((l + r) / 2)) $(((t + b) / 2))
}

# Opens the map from the main screen; prints the refresh line, then the main-thread lines.
open_map() {
  adb logcat -c
  tap_desc "BSSID map"
  wait_log '^map: refresh ' 600
  wait_log '^map: communities ' 60
  wait_log '^map: labels ' 60
}

# Value after "$1" in gfxinfo output $2 (first match).
gfx() { sed -nE "s/^ *$1: *([^ ]+).*/\1/p" <<<"$2" | head -n 1; }

[[ "$(adb get-state 2>/dev/null || true)" == device ]] || die "no device $ANDROID_SERIAL (start the AVD, see CLAUDE.md)"
qemu="$(adb shell getprop ro.kernel.qemu | tr -d '\r')$(adb shell getprop ro.boot.qemu | tr -d '\r')"
[[ "$qemu" == *1* ]] || die "$ANDROID_SERIAL is not an emulator; refusing"
adb shell pm path "$PKG" >/dev/null 2>&1 || die "$PKG is not installed on $ANDROID_SERIAL"

if [[ -n "$PRESET" ]]; then
  echo "== seeding '$PRESET'"
  adb logcat -c
  adb shell am broadcast -n "$RECEIVER" --es seed "$PRESET" >/dev/null
  seeded="$(wait_log '^debug( seed|: failed)' 600)"
  echo "$seeded"
  [[ "$seeded" == "debug seed: "*" ms" ]] || die "seeding failed: $seeded"
fi

echo "== cold start, open map"
adb shell am force-stop "$PKG"
adb shell am start -W -n "$ACTIVITY" >/dev/null
opened="$(open_map)"
echo "$opened"
sleep 3 # let the first frames and bubble decisions settle

echo "== tour"
adb shell dumpsys gfxinfo "$PKG" reset >/dev/null
adb logcat -c
adb shell am broadcast -n "$RECEIVER" --ez tour true >/dev/null
started="$(wait_log '^debug tour: ' 10)"
[[ "$started" == "debug tour: started" ]] || die "tour did not start: $started"
wait_log '^map: tour phase sweep ' "$TOUR_TIMEOUT" >/dev/null
tour="$(log | grep -E '^map: tour ')"
gfxinfo="$(adb shell dumpsys gfxinfo "$PKG" | tr -d '\r')"
echo "$tour"

echo "== back, reopen map"
adb shell input keyevent KEYCODE_BACK
sleep 2
reopened="$(open_map)"
echo "$reopened"

refresh() { grep -E '^map: refresh ' <<<"$1" | sed -E 's/^map: refresh //'; }
ms() { grep -E "^map: $2 " <<<"$1" | sed -nE "s/^map: $2 ([0-9]+) ms.*/\1/p"; }
janky="$(sed -nE 's/^ *Janky frames: *([0-9]+) \(([0-9.]+)%\).*/\1 (\2 %)/p' <<<"$gfxinfo" | head -n 1)"

cat <<EOF

== summary ($(adb shell getprop ro.product.model | tr -d '\r'), $PKG${PRESET:+, seeded $PRESET})
cold open   : $(refresh "$opened")
              main thread: communities $(ms "$opened" communities) ms, labels $(ms "$opened" labels) ms
warm reopen : $(refresh "$reopened")
              main thread: communities $(ms "$reopened" communities) ms, labels $(ms "$reopened" labels) ms
tour        : $(grep -E '^map: tour frames=' <<<"$tour" | sed 's/^map: tour //')
gfxinfo     : frames $(gfx 'Total frames rendered' "$gfxinfo"), janky $janky, p50 $(gfx '50th percentile' "$gfxinfo"), p90 $(gfx '90th percentile' "$gfxinfo"), p95 $(gfx '95th percentile' "$gfxinfo"), p99 $(gfx '99th percentile' "$gfxinfo")
EOF
