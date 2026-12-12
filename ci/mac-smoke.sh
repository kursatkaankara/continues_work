#!/usr/bin/env bash
# macOS smoke test: launch the built app with an auto-started focus session and
# take a screenshot of the window.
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
if [ "$alive" = 0 ]; then
  echo "app exited early"
  exit 1
fi
