#!/usr/bin/env bash
# Emulator smoke test: install the APK, start a focus session through a share
# intent, confirm it, pin the home screen widget and tap it, taking screenshots
# along the way. With a debug APK it then runs the frame capture self-test.
#   ci/android-smoke.sh <apk> <out-dir> [youtube-link] [debug-apk]
set -uo pipefail
APK="$1"
OUT="$2"
# M7lc1UVf-VE: the sample video of the IFrame API documentation (always embeddable).
LINK="${3:-https://www.youtube.com/watch?v=M7lc1UVf-VE}"
DEBUG_APK="${4:-}"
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

# Prints "x y" of the centre of the last node whose attribute $2 (text,
# content-desc, resource-id) fully matches the case-insensitive regex $3.
find_node() {
  python3 - "$@" <<'PY' 2>/dev/null
import re, sys
xml = open(sys.argv[1], encoding="utf-8").read()
attr, pat = sys.argv[2], re.compile(sys.argv[3], re.I)
best = None
for node in re.findall(r"<node [^>]*>", xml):
    m = re.search(r"\s" + re.escape(attr) + r"=\"([^\"]*)\"", node)
    b = re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", node)
    if m and b and pat.fullmatch(m.group(1)):
        best = b
if best:
    x0, y0, x1, y1 = map(int, best.groups())
    print((x0 + x1) // 2, (y0 + y1) // 2)
PY
}

tap_node() {
  dismiss_system_dialogs
  local ui xy
  ui=$(dump_ui)
  xy=$(find_node "$ui" "$1" "$2")
  if [ -n "$xy" ]; then
    echo "tap $1~'$2' at $xy"
    adb shell input tap $xy
  else
    echo "$1~'$2' not found on screen"
  fi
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

# Home screen widget: pin it from Settings, look at it, tap it.
tap_node content-desc "Ayarlar"
sleep 3
for _ in 1 2 3 4 5; do
  xy=$(find_node "$(dump_ui)" text "Ana ekrana ekle")
  [ -n "$xy" ] && break
  adb shell input swipe 540 1700 540 900 300
  sleep 1
done
shot 5-settings
tap_text "Ana ekrana ekle"
sleep 4
shot 6-pin-dialog
# Launcher3: "Add to home screen" (older: "ADD AUTOMATICALLY").
tap_node text "add.*"
sleep 4
adb shell input keyevent KEYCODE_BACK
sleep 2
adb shell input keyevent KEYCODE_HOME
sleep 10
shot 7-home-widget
ui=$(dump_ui)
echo "widget views on the home screen:"
grep -o "<node [^>]*resource-id=\"$PKG:id/[^>]*>" "$ui" \
  | sed -E 's/.*text="([^"]*)".*resource-id="[^:]*:id\/([^"]*)".*/  \2: \1/' || echo "  (none)"
adb shell dumpsys appwidget | grep -iE "continuewatch|ResumeWidget" | head -n 10
xy=$(find_node "$ui" resource-id "$PKG:id/widget_title")
if [ -n "$xy" ]; then
  echo "tap widget at $xy"
  adb shell input tap $xy
  sleep 15
  shot 8-widget-resume
else
  echo "widget not found on the home screen"
fi

adb logcat -d > "$OUT/logcat.txt"
echo "app pid now: $(adb shell pidof "$PKG" | tr -d '\r')"
echo "---- app log ----"
grep -E " ${PID:-NOPID} .*(ContinueWatch|chromium|AndroidRuntime|libc|DEBUG)" "$OUT/logcat.txt" \
  | grep -v '"t":"tick"' | tail -n 100
echo "---- system log about the app ----"
grep -iE "continuewatch|Fatal signal|ANR in" "$OUT/logcat.txt" | grep -v " ${PID:-NOPID} " \
  | grep -vE "Config changes|Current config|Sending to IME|finishDrawing|RemoteToken" | tail -n 40

# Frame capture self-test (debug build, same key): a local video stands in for
# YouTube, whose bot check blocks playback on CI machines.
if [ -n "$DEBUG_APK" ] && [ -f "$DEBUG_APK" ]; then
  echo "---- frame capture self-test ----"
  adb logcat -c
  adb install -r "$DEBUG_APK" || echo "debug install failed"
  adb shell am start -W -n "$PKG/.SelfTestActivity"
  sleep 16
  shot 9-selftest
  adb exec-out run-as "$PKG" cat files/selftest-raw.jpg > "$OUT/selftest-raw.jpg" 2>/dev/null
  adb exec-out run-as "$PKG" cat files/selftest.jpg > "$OUT/selftest.jpg" 2>/dev/null
  ls -la "$OUT"/selftest*.jpg
  bash "$HERE/emit-image.sh" "$OUT/selftest-raw.jpg" android-selftest-raw
  bash "$HERE/emit-image.sh" "$OUT/selftest.jpg" android-selftest
  adb logcat -d > "$OUT/logcat-selftest.txt"
  grep -E "frame selftest|chromium.*(video|media)" "$OUT/logcat-selftest.txt" | tail -n 20
  cat "$OUT/logcat-selftest.txt" >> "$OUT/logcat.txt"
fi

if grep -A2 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG"; then
  echo "app crashed"
  exit 1
fi
exit 0
