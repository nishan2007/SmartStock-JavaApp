#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
WORKER_DIR="$ROOT_DIR/cloudflare/smartstock-update-download"
R2_BUCKET="smartstock-updates"
R2_BUCKET_REFERENCE="r2:$R2_BUCKET"

usage() {
  echo "Usage: $0 [--stage-only] <artifact.zip> <version> <build-number> <mac|windows|linux> [release-notes-file] [installer.exe|installer.dmg|installer.pkg]" >&2
  echo "  --stage-only uploads and verifies the update ZIP without changing the release feed or installer." >&2
}

STAGE_ONLY=0
if [[ "${1:-}" == "--stage-only" ]]; then
  STAGE_ONLY=1
  shift
  if [[ $# -gt 5 ]]; then usage; exit 2; fi
fi

if [[ $# -lt 4 || $# -gt 6 ]]; then
  usage
  exit 2
fi

ARTIFACT_PATH="$1"
VERSION="$2"
BUILD_NUMBER="$3"
PLATFORM="$4"
NOTES_FILE="${5:-}"
INSTALLER_PATH="${6:-}"
if command -v cygpath >/dev/null 2>&1; then
  ARTIFACT_PATH="$(cygpath -u "$ARTIFACT_PATH")"
  [[ -z "$NOTES_FILE" ]] || NOTES_FILE="$(cygpath -u "$NOTES_FILE")"
  [[ -z "$INSTALLER_PATH" ]] || INSTALLER_PATH="$(cygpath -u "$INSTALLER_PATH")"
fi

if [[ ! -f "$ARTIFACT_PATH" ]]; then
  echo "Artifact not found: $ARTIFACT_PATH" >&2
  exit 1
fi
ARTIFACT_PATH="$(cd "$(dirname "$ARTIFACT_PATH")" && pwd)/$(basename "$ARTIFACT_PATH")"
node "$ROOT_DIR/tools/verify-app-update.mjs" "$ARTIFACT_PATH" "$VERSION" --check-model-hosting
if [[ "$STAGE_ONLY" == 0 && -z "$INSTALLER_PATH" ]]; then
  case "$PLATFORM" in
    windows) INSTALLER_PATH="$(dirname "$ARTIFACT_PATH")/smartstock-windows-setup-$VERSION.exe" ;;
    mac) INSTALLER_PATH="$(dirname "$ARTIFACT_PATH")/smartstock-mac-$VERSION.dmg" ;;
  esac
  [[ -f "$INSTALLER_PATH" ]] || INSTALLER_PATH=""
fi
if [[ -n "$INSTALLER_PATH" ]]; then
  [[ -f "$INSTALLER_PATH" ]] || { echo 'Installer file was not found.' >&2; exit 1; }
  INSTALLER_PATH="$(cd "$(dirname "$INSTALLER_PATH")" && pwd)/$(basename "$INSTALLER_PATH")"
  if [[ -z "${SMARTSTOCK_INSTALLER_PUBLISH_KEY:-}" ]]; then
    echo 'Configure SMARTSTOCK_INSTALLER_PUBLISH_KEY to publish the packaged installer.' >&2
    exit 1
  fi
fi
case "$PLATFORM" in
  mac|windows|linux) ;;
  *)
    echo "Platform must be mac, windows, or linux." >&2
    exit 1
    ;;
esac
if [[ ! "$VERSION" =~ ^[0-9]+(\.[0-9]+){1,3}([._-][A-Za-z0-9]+)?$ ]]; then
  echo "Version is invalid: $VERSION" >&2
  exit 1
fi
if [[ ! "$BUILD_NUMBER" =~ ^[0-9]+$ ]]; then
  echo "Build number must be a positive integer." >&2
  exit 1
fi
VERSION_CORE="${VERSION%%[-_]*}"
IFS='.' read -r VERSION_MAJOR VERSION_MINOR VERSION_PATCH VERSION_REVISION <<<"$VERSION_CORE"
VERSION_PATCH="${VERSION_PATCH:-0}"
VERSION_REVISION="${VERSION_REVISION:-0}"
EXPECTED_BUILD_NUMBER=$((10#$VERSION_MAJOR * 100000 + 10#$VERSION_MINOR * 1000 + 10#$VERSION_PATCH))
if (( VERSION_REVISION > 0 )); then
  EXPECTED_BUILD_NUMBER=$((EXPECTED_BUILD_NUMBER * 100 + 10#$VERSION_REVISION))
fi
if (( 10#$BUILD_NUMBER != EXPECTED_BUILD_NUMBER )); then
  echo "Build number $BUILD_NUMBER does not match version $VERSION (expected $EXPECTED_BUILD_NUMBER)." >&2
  exit 1
fi
if [[ -n "$NOTES_FILE" && ! -f "$NOTES_FILE" ]]; then
  echo "Release notes file not found: $NOTES_FILE" >&2
  exit 1
fi
if [[ -n "$NOTES_FILE" ]]; then
  NOTES_FILE="$(cd "$(dirname "$NOTES_FILE")" && pwd)/$(basename "$NOTES_FILE")"
fi
if [[ "$STAGE_ONLY" == 0 && ( -z "${SUPABASE_URL:-}" || -z "${SUPABASE_SECRET_KEY:-${SUPABASE_SERVICE_ROLE_KEY:-}}" ) ]]; then
  echo "Set SUPABASE_URL and SUPABASE_SECRET_KEY (or legacy SUPABASE_SERVICE_ROLE_KEY)." >&2
  exit 1
fi
if ! command -v jq >/dev/null 2>&1; then
  echo "jq is required to publish release metadata." >&2
  exit 1
fi
wrangler() {
  if command -v npx >/dev/null 2>&1; then
    npx wrangler "$@"
  elif command -v node >/dev/null 2>&1 && [[ -f "$WORKER_DIR/node_modules/wrangler/bin/wrangler.js" ]]; then
    node "$WORKER_DIR/node_modules/wrangler/bin/wrangler.js" "$@"
  else
    echo "Node.js and the local Wrangler dependency are required to publish updates." >&2
    return 127
  fi
}

ARTIFACT_NAME="$(basename "$ARTIFACT_PATH")"
sha256_file() {
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    sha256sum "$1" | awk '{print $1}'
  fi
}
file_size() {
  if stat -f '%z' "$1" >/dev/null 2>&1; then
    stat -f '%z' "$1"
  else
    stat -c '%s' "$1"
  fi
}
LOCAL_SHA256="$(sha256_file "$ARTIFACT_PATH")"
LOCAL_SIZE="$(file_size "$ARTIFACT_PATH")"
# Release objects are content-addressed so retrying an already-published build
# with different bytes cannot overwrite the artifact referenced by its metadata.
OBJECT_KEY="$PLATFORM/$VERSION/$LOCAL_SHA256/$ARTIFACT_NAME"
OBJECT_PATH="$R2_BUCKET/$OBJECT_KEY"
VERIFY_FILE="$(mktemp "${TMPDIR:-/tmp}/smartstock-r2-verify.XXXXXX")"
PAYLOAD_FILE="$(mktemp "${TMPDIR:-/tmp}/smartstock-release-payload.XXXXXX")"
trap 'rm -f "$VERIFY_FILE" "$PAYLOAD_FILE"' EXIT

echo "Uploading $ARTIFACT_NAME to R2 as $OBJECT_KEY..."
(
  cd "$WORKER_DIR"
  wrangler r2 object put "$OBJECT_PATH" \
    --remote \
    --file "$ARTIFACT_PATH" \
    --content-type "application/zip" \
    --content-disposition "attachment; filename=\"$ARTIFACT_NAME\"" \
    --force
)

echo "Downloading the stored object for byte-for-byte verification..."
(
  cd "$WORKER_DIR"
  wrangler r2 object get "$OBJECT_PATH" --remote --file "$VERIFY_FILE"
)
REMOTE_SHA256="$(sha256_file "$VERIFY_FILE")"
REMOTE_SIZE="$(file_size "$VERIFY_FILE")"
if [[ "$REMOTE_SHA256" != "$LOCAL_SHA256" || "$REMOTE_SIZE" != "$LOCAL_SIZE" ]] || ! cmp -s "$ARTIFACT_PATH" "$VERIFY_FILE"; then
  echo "R2 verification failed. Supabase release metadata was not published." >&2
  echo "Expected size/SHA-256: $LOCAL_SIZE $LOCAL_SHA256" >&2
  echo "Stored size/SHA-256:   $REMOTE_SIZE $REMOTE_SHA256" >&2
  exit 1
fi

RELEASE_NOTES=""
if [[ -n "$NOTES_FILE" ]]; then
  RELEASE_NOTES="$(<"$NOTES_FILE")"
fi
PUBLISHED_AT="$(date -u '+%Y-%m-%dT%H:%M:%SZ')"
PAYLOAD="$(jq -n \
  --arg version "$VERSION" \
  --argjson build_number "$BUILD_NUMBER" \
  --arg platform "$PLATFORM" \
  --arg artifact_bucket "$R2_BUCKET_REFERENCE" \
  --arg artifact_path "$OBJECT_KEY" \
  --arg sha256 "$LOCAL_SHA256" \
  --argjson file_size_bytes "$LOCAL_SIZE" \
  --arg release_notes "$RELEASE_NOTES" \
  --arg published_at "$PUBLISHED_AT" \
  '{
    version: $version,
    build_number: $build_number,
    platform: $platform,
    artifact_bucket: $artifact_bucket,
    artifact_path: $artifact_path,
    sha256: $sha256,
    file_size_bytes: $file_size_bytes,
    release_notes: $release_notes,
    required: false,
    published: true,
    published_at: $published_at
  }')"
printf '%s' "$PAYLOAD" >"$PAYLOAD_FILE"
jq -e . "$PAYLOAD_FILE" >/dev/null

if [[ "$STAGE_ONLY" == 1 ]]; then
  echo "Verified R2 object. No release or installer was published. Proposed release metadata:"
  jq -c 'del(.published_at)' "$PAYLOAD_FILE"
  exit 0
fi

SUPABASE_SERVER_KEY="${SUPABASE_SECRET_KEY:-${SUPABASE_SERVICE_ROLE_KEY}}"
CURL_HEADERS=(
  -H "apikey: $SUPABASE_SERVER_KEY"
  -H "Content-Type: application/json"
  -H "Accept: application/json"
  -H "Prefer: return=representation"
)
if [[ "$SUPABASE_SERVER_KEY" != sb_secret_* ]]; then
  CURL_HEADERS+=(-H "Authorization: Bearer $SUPABASE_SERVER_KEY")
fi

echo "Publishing the verified release in Supabase..."
RESPONSE="$(curl -sS -X POST \
  "${CURL_HEADERS[@]}" \
  --data-binary "@$PAYLOAD_FILE" \
  "${SUPABASE_URL%/}/rest/v1/app_releases")"

PUBLISHED_PATH="$(jq -r 'if type == "array" and length == 1 then .[0].artifact_path else empty end' <<<"$RESPONSE")"
PUBLISHED_SHA256="$(jq -r 'if type == "array" and length == 1 then .[0].sha256 else empty end' <<<"$RESPONSE")"
if [[ "$PUBLISHED_PATH" != "$OBJECT_KEY" || "$PUBLISHED_SHA256" != "$LOCAL_SHA256" ]]; then
  echo "Supabase did not return the expected release row." >&2
  jq -c '{code,message,details,hint}' <<<"$RESPONSE" >&2 2>/dev/null || true
  exit 1
fi

echo "Published SmartStock $VERSION build $BUILD_NUMBER for $PLATFORM."
echo "R2 object: $OBJECT_KEY"
echo "Size: $LOCAL_SIZE bytes"
echo "SHA-256: $LOCAL_SHA256"
node "$ROOT_DIR/tools/hosted-release-retention.mjs" < "$PAYLOAD_FILE"
if [[ -n "$INSTALLER_PATH" ]]; then
  node "$ROOT_DIR/tools/publish-installer.mjs" "$INSTALLER_PATH" "$VERSION" "$BUILD_NUMBER" "$PLATFORM"
else
  echo 'Update-only publication: no first-install package was selected for the download portal.'
fi
