#!/usr/bin/env bash
# Emulator smoke test: install the APK, start a focus session through a share
# intent, confirm it and take screenshots along the way.
#   ci/android-smoke.sh <apk> <out-dir> [youtube-link]
set -uo pipefail
APK="$1"
OUT="$2"
# M7lc1UVf-VE: the sample video of the IFrame API documentation (always embeddable).
LINK="${3:-https://www.youtube.com/watch?v=M7lc1UVf-VE}"
PKG=io.github.kursatkaankara.continuewatch
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$OUT"
N=0

dump_ui() {
  N=$((N + 1))
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui-$N.xml" >/dev/null 2>&1
  echo "$OUT/ui-$N.xml"
}

# Prints "x y" of the centre of the last node whose text is exactly $2.
find_xy() {
  python3 -c '
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
hits = re.findall(r"text=\"" + re.escape(sys.argv[2]) + r"\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", xml)
if hits:
    x0, y0, x1, y1 = map(int, hits[-1])
    print((x0 + x1) // 2, (y0 + y1) // 2)
' "$1" "$2" 2>/dev/null
}

# The CI emulator is slow: system apps sometimes show "isn't responding".
dismiss_system_dialogs() {
  for _ in 1 2 3; do
    local ui xy
    ui=$(dump_ui)
    grep -q "isn.t responding" "$ui" 2>/dev/null || return 0
    xy=$(find_xy "$ui" "Wait")
    [ -n "$xy" ] || return 0
    echo "dismissing system ANR dialog"
    adb shell input tap $xy
    sleep 3
  done
}

tap_text() {
  dismiss_system_dialogs
  local ui xy
  ui=$(dump_ui)
  xy=$(find_xy "$ui" "$1")
  if [ -n "$xy" ]; then
    echo "tap '$1' at $xy"
    adb shell input tap $xy
  else
    echo "'$1' not found on screen"
  fi
}

shot() {
  dismiss_system_dialogs
  echo "== $1: top activity: $(adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | tr -s ' ')"
  adb exec-out screencap -p > "$OUT/$1.png"
  bash "$HERE/emit-image.sh" "$OUT/$1.png" "android-$1"
}

adb install -r "$APK" || exit 1
adb shell svc power stayon true
adb shell settings put system screen_off_timeout 1800000
# Let the freshly booted system settle before measuring anything.
sleep 30
dismiss_system_dialogs
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity"
sleep 15
PID=$(adb shell pidof "$PKG" | tr -d '\r')
echo "app pid: $PID"
shot 1-launch

adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "$LINK" -n "$PKG/.MainActivity"
sleep 12
shot 2-confirm
tap_text "Başlat"
sleep 35
shot 3-session

# Landscape: the player goes full screen while a session is active.
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
sleep 8
shot 4-landscape
adb shell settings put system user_rotation 0
sleep 4

adb logcat -d > "$OUT/logcat.txt"
echo "app pid now: $(adb shell pidof "$PKG" | tr -d '\r')"
echo "---- app log ----"
grep -E " ${PID:-NOPID} .*(ContinueWatch|chromium|AndroidRuntime|libc|DEBUG)" "$OUT/logcat.txt" \
  | grep -v '"t":"tick"' | tail -n 100
echo "---- system log about the app ----"
grep -iE "continuewatch|Fatal signal|ANR in" "$OUT/logcat.txt" | grep -v " ${PID:-NOPID} " \
  | grep -vE "Config changes|Current config|Sending to IME|finishDrawing|RemoteToken" | tail -n 40
if grep -A2 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; then
  echo "app crashed"
  exit 1
fi
exit 0
