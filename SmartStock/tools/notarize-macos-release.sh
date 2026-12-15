#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
RELEASE_DIR="${SMARTSTOCK_MAC_RELEASE_DIR:-$ROOT_DIR/target/release-mac}"
DEVELOPER_ID_APPLICATION="${DEVELOPER_ID_APPLICATION:-}"
NOTARY_PROFILE="${NOTARY_PROFILE:-SmartStockNotary}"

usage() {
  cat <<'EOF'
Notarize SmartStock for macOS.

Prerequisites:
  1. Apple Developer Program membership.
  2. Xcode command line tools installed.
  3. A "Developer ID Application" certificate in Keychain.
  4. A notarytool keychain profile, created once with:

     xcrun notarytool store-credentials SmartStockNotary \
       --apple-id you@example.com \
       --team-id YOURTEAMID \
       --password APP-SPECIFIC-PASSWORD

Usage:
  DEVELOPER_ID_APPLICATION="Developer ID Application: Your Name (TEAMID)" \
  bash tools/notarize-macos-release.sh

Optional:
  NOTARY_PROFILE=SmartStockNotary
  SMARTSTOCK_MAC_RELEASE_DIR=/absolute/path/to/prepared-release
EOF
}

if [[ "${1:-}" == "--help" || "${1:-}" == "-h" ]]; then
  usage
  exit 0
fi

if [[ -z "$DEVELOPER_ID_APPLICATION" ]]; then
  usage >&2
  echo >&2
  echo "Missing DEVELOPER_ID_APPLICATION." >&2
  exit 1
fi

require_command() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "Missing required command: $1" >&2
    exit 1
  fi
}

require_command codesign
require_command xcrun
require_command ditto
require_command hdiutil
require_command shasum

if [[ "$RELEASE_DIR" != /* || ! -d "$RELEASE_DIR" ]]; then
  echo 'Select the absolute directory of the prepared Mac release.' >&2
  exit 1
fi
WORK_DIR="$(mktemp -d /tmp/smartstock-mac-notary.XXXXXX)"
APP_BUNDLE="$WORK_DIR/SmartStock.app"
DMG_STAGING_DIR="$WORK_DIR/dmg-root"

cd "$ROOT_DIR"
trap 'rm -rf "$WORK_DIR"' EXIT

clear_extended_attributes() {
  local target="$1"
  if [[ -e "$target" ]]; then
    find "$target" -exec xattr -c {} + 2>/dev/null || true
  fi
}

shopt -s nullglob
archives=("$RELEASE_DIR"/smartstock-mac-[0-9]*.zip)
if [[ "${#archives[@]}" != 1 || "${archives[0]}" == *.notary.zip ]]; then
  echo "Select a release directory with exactly one prepared SmartStock Mac update ZIP." >&2
  exit 1
fi
ZIP_PATH="${archives[0]}"
(cd "$RELEASE_DIR" && shasum -a 256 -c "$(basename "$ZIP_PATH").sha256" &&
  shasum -a 256 -c smartstock-ai-model-migration.jar.sha256)

echo "Extracting release zip"
ditto -x -k "$ZIP_PATH" "$WORK_DIR"

JAR_PATH="$(find "$APP_BUNDLE/Contents/app" -maxdepth 1 -name 'inventory-management-*.jar' -type f | sort | tail -n 1)"
if [[ -z "$JAR_PATH" ]]; then
  echo "Missing SmartStock jar inside $APP_BUNDLE." >&2
  exit 1
fi
JAR_NAME="$(basename "$JAR_PATH")"
VERSION="${JAR_NAME#inventory-management-}"
VERSION="${VERSION%.jar}"
IFS='.' read -r VERSION_MAJOR VERSION_MINOR VERSION_PATCH <<< "$VERSION"
if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ || "$ZIP_PATH" != "$RELEASE_DIR/smartstock-mac-$VERSION.zip" ]]; then
  echo 'The update filename and packaged SmartStock version do not match.' >&2
  exit 1
fi
BUILD_NUMBER=$((10#$VERSION_MAJOR * 100000 + 10#$VERSION_MINOR * 1000 + 10#$VERSION_PATCH))

# Preserve the exact accepted input even if a signing or notarization step fails.
INPUT_DIR="$RELEASE_DIR"
RELEASE_DIR="$(mktemp -d "$INPUT_DIR/notarized.XXXXXXXX")"
cp "$INPUT_DIR"/smartstock-ai-model-migration.jar{,.sha256} "$RELEASE_DIR/"
ZIP_PATH="$RELEASE_DIR/smartstock-mac-$VERSION.zip"
DMG_PATH="$RELEASE_DIR/smartstock-mac-$VERSION.dmg"
NOTARY_ZIP="$WORK_DIR/smartstock-mac-$VERSION.notary.zip"

echo "Signing SmartStock.app"
umask 022
chmod -R a+rX,go-w "$APP_BUNDLE"
clear_extended_attributes "$APP_BUNDLE"
codesign --force --deep --options runtime --timestamp \
  --sign "$DEVELOPER_ID_APPLICATION" \
  "$APP_BUNDLE"

codesign --verify --deep --strict --verbose=2 "$APP_BUNDLE"
spctl --assess --type execute --verbose=4 "$APP_BUNDLE" || true

echo "Creating notarization zip"
ditto -c -k --keepParent "$APP_BUNDLE" "$NOTARY_ZIP"

echo "Submitting SmartStock.app to Apple notary service"
xcrun notarytool submit "$NOTARY_ZIP" \
  --keychain-profile "$NOTARY_PROFILE" \
  --wait

echo "Stapling notarization ticket to SmartStock.app"
xcrun stapler staple "$APP_BUNDLE"
xcrun stapler validate "$APP_BUNDLE"

echo "Rebuilding signed update zip"
ditto -c -k --keepParent --norsrc --noextattr --noqtn --noacl "$APP_BUNDLE" "$ZIP_PATH"
ditto --norsrc --noextattr --noqtn --noacl "$APP_BUNDLE" "$RELEASE_DIR/SmartStock.app"
codesign --verify --deep --strict "$RELEASE_DIR/SmartStock.app"
spctl --assess --type execute --verbose=4 "$RELEASE_DIR/SmartStock.app"
node "$ROOT_DIR/tools/verify-app-update.mjs" "$ZIP_PATH" "$VERSION"

echo "Rebuilding DMG"
mkdir -p "$DMG_STAGING_DIR"
cp -R "$APP_BUNDLE" "$DMG_STAGING_DIR/"
ln -s /Applications "$DMG_STAGING_DIR/Applications"
cat > "$DMG_STAGING_DIR/INSTALL.txt" <<EOF
Install SmartStock

Drag SmartStock.app onto Applications.
EOF
hdiutil create -volname "SmartStock" -srcfolder "$DMG_STAGING_DIR" -ov -format UDZO "$DMG_PATH" >/dev/null

echo "Signing DMG with Developer ID Application certificate"
codesign --force --timestamp --sign "$DEVELOPER_ID_APPLICATION" "$DMG_PATH"

echo "Submitting DMG to Apple notary service"
xcrun notarytool submit "$DMG_PATH" \
  --keychain-profile "$NOTARY_PROFILE" \
  --wait

echo "Stapling notarization ticket to DMG"
xcrun stapler staple "$DMG_PATH"
xcrun stapler validate "$DMG_PATH"
spctl --assess --type open --context context:primary-signature --verbose=4 "$DMG_PATH"

(cd "$RELEASE_DIR" && for file in "$(basename "$ZIP_PATH")" "$(basename "$DMG_PATH")"; do
  shasum -a 256 "$file" >"$file.sha256"
done)
SHA256="$(shasum -a 256 "$ZIP_PATH" | awk '{print $1}')"
SIZE_BYTES="$(wc -c < "$ZIP_PATH" | tr -d ' ')"

cat <<EOF

Notarized Mac update zip: $ZIP_PATH
Notarized Mac bootstrap DMG: $DMG_PATH
Version: $VERSION
SHA-256: $SHA256
Size bytes: $SIZE_BYTES

Build number: $BUILD_NUMBER
Verify the installed app before publishing with tools/publish-r2-update.sh.
EOF
