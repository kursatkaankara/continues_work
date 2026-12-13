#!/usr/bin/env bash
# macOS smoke test: launch the built app with an auto-started focus session and
# take a screenshot of the window, then run the frame capture self-test on a
# local video (YouTube's bot check blocks playback on CI machines).
#   ci/mac-smoke.sh <path to .app> <out-dir> [youtube-link]
set -uo pipefail
APP="$1"
OUT="$2"
# M7lc1UVf-VE: the sample video of the IFrame API documentation (always embeddable).
LINK="${3:-https://www.youtube.com/watch?v=M7lc1UVf-VE}"
mkdir -p "$OUT"

CW_AUTOTEST_LINK="$LINK" "$APP/Contents/MacOS/ContinueWatch" > "$OUT/app.log" 2>&1 &
PID=$!
sleep 40
alive=1
kill -0 "$PID" 2>/dev/null || alive=0
screencapture -x "$OUT/mac-session.png" || echo "screencapture failed"
bash "$(dirname "$0")/emit-image.sh" "$OUT/mac-session.png" mac-session
kill "$PID" 2>/dev/null
sleep 2
kill -9 "$PID" 2>/dev/null
echo "---- app log ----"
tail -n 80 "$OUT/app.log"

echo "---- frame capture self-test ----"
VIDEO="$(cd "$(dirname "$0")" && pwd)/testdata/sample.mp4"
CW_SELFTEST_VIDEO="$VIDEO" CW_SELFTEST_OUT="$OUT/mac-selftest.jpg" \
  "$APP/Contents/MacOS/ContinueWatch" > "$OUT/selftest.log" 2>&1 &
PID2=$!
sleep 18
screencapture -x "$OUT/mac-selftest-window.png" || true
bash "$(dirname "$0")/emit-image.sh" "$OUT/mac-selftest-window.png" mac-selftest-window
kill "$PID2" 2>/dev/null
sleep 2
kill -9 "$PID2" 2>/dev/null
grep -E "frame selftest" "$OUT/selftest.log" || echo "no self-test result"
ls -la "$OUT"/mac-selftest.jpg 2>/dev/null
bash "$(dirname "$0")/emit-image.sh" "$OUT/mac-selftest.jpg" mac-selftest

if [ "$alive" = 0 ]; then
  echo "app exited early"
  exit 1
fi
