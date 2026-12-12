#!/usr/bin/env bash
# Prints a (downscaled) screenshot as base64 into the job log, so it can be
# inspected even where artifact downloads are not reachable.
#   ci/emit-image.sh <image> <label>
f="$1"
label="$2"
[ -f "$f" ] || exit 0
small="${f%.*}.small.jpg"
if command -v sips >/dev/null 2>&1; then
  sips -s format jpeg -s formatOptions 55 -Z 1100 "$f" --out "$small" >/dev/null 2>&1 || cp "$f" "$small"
elif command -v convert >/dev/null 2>&1; then
  convert "$f" -resize 600x -quality 60 "$small" 2>/dev/null || cp "$f" "$small"
else
  cp "$f" "$small"
fi
echo "-----BEGIN IMAGE $label-----"
base64 < "$small" | tr -d '\n' | fold -w 120
echo
echo "-----END IMAGE $label-----"
