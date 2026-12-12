#!/usr/bin/env bash
# Emulator smoke test: install the APK, start a focus session through a share
# intent, confirm it and take screenshots along the way.
#   ci/android-smoke.sh <apk> <out-dir> [youtube-link]
set -uo pipefail
APK="$1"
OUT="$2"
LINK="${3:-https://www.youtube.com/watch?v=aqz-KE-bpKQ}"
PKG=io.github.kursatkaankara.continuewatch
mkdir -p "$OUT"

shot() {
  adb exec-out screencap -p > "$OUT/$1.png"
  bash "$(dirname "$0")/emit-image.sh" "$OUT/$1.png" "android-$1"
}

tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  adb pull /sdcard/ui.xml "$OUT/ui-$2.xml" >/dev/null
  local xy
  xy=$(python3 -c '
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
hits = re.findall(r"text=\"" + re.escape(sys.argv[2]) + r"\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", xml)
if hits:
    x0, y0, x1, y1 = map(int, hits[-1])
    print((x0 + x1) // 2, (y0 + y1) // 2)
' "$OUT/ui-$2.xml" "$1")
  if [ -n "$xy" ]; then
    echo "tap '$1' at $xy"
    adb shell input tap $xy
  else
    echo "'$1' not found on screen"
  fi
}

adb install -r "$APK" || exit 1
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity"
sleep 15
shot 1-launch

adb shell am start -W -a android.intent.action.SEND -t text/plain \
  --es android.intent.extra.TEXT "$LINK" -n "$PKG/.MainActivity"
sleep 12
shot 2-confirm
tap_text "Başlat" confirm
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
echo "---- app log ----"
grep -E "ContinueWatch|chromium|AndroidRuntime" "$OUT/logcat.txt" | tail -n 80
if grep -A2 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; then
  echo "app crashed"
  exit 1
fi
exit 0
