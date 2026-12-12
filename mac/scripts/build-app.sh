#!/usr/bin/env bash
# Builds "Continue Watch.app" (universal: arm64 + x86_64), ad-hoc signs it and
# packs it as a DMG and a zip into mac/dist.
#   CW_VERSION=1.0.5 CW_BUILD_NUMBER=5 mac/scripts/build-app.sh
set -euo pipefail

cd "$(dirname "$0")/.."
VERSION="${CW_VERSION:-0.1.0-dev}"
BUILD="${CW_BUILD_NUMBER:-1}"
NAME="Continue Watch"
DIST="dist"
APP="$DIST/$NAME.app"

rm -rf "$DIST"
mkdir -p "$DIST"

echo "==> swift build (universal)"
swift build -c release --arch arm64 --arch x86_64
BIN_DIR="$(swift build -c release --arch arm64 --arch x86_64 --show-bin-path)"

echo "==> assembling $APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$BIN_DIR/ContinueWatch" "$APP/Contents/MacOS/ContinueWatch"
sed -e "s/__VERSION__/$VERSION/" -e "s/__BUILD__/$BUILD/" Resources/Info.plist > "$APP/Contents/Info.plist"
printf 'APPL????' > "$APP/Contents/PkgInfo"
cp ../shared/player.html "$APP/Contents/Resources/player.html"

ICONSET="$DIST/AppIcon.iconset"
mkdir -p "$ICONSET"
for size in 16 32 128 256 512; do
  sips -z $size $size Resources/AppIcon.png --out "$ICONSET/icon_${size}x${size}.png" >/dev/null
  double=$((size * 2))
  sips -z $double $double Resources/AppIcon.png --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns"
rm -rf "$ICONSET"

echo "==> signing (ad-hoc)"
codesign --force --deep --sign - "$APP"
codesign --verify --verbose=2 "$APP"
lipo -info "$APP/Contents/MacOS/ContinueWatch"

echo "==> packaging"
STAGE="$DIST/dmg"
mkdir -p "$STAGE"
cp -R "$APP" "$STAGE/"
ln -s /Applications "$STAGE/Applications"
# hdiutil occasionally fails with "Resource busy" on CI machines: retry.
for attempt in 1 2 3 4; do
  if hdiutil create -volname "$NAME" -srcfolder "$STAGE" -ov -format UDZO "$DIST/ContinueWatch-mac-$VERSION.dmg"; then break; fi
  [ "$attempt" = 4 ] && exit 1
  sleep $((attempt * 5))
done
rm -rf "$STAGE"
ditto -c -k --keepParent "$APP" "$DIST/ContinueWatch-mac-$VERSION.zip"

ls -la "$DIST"
