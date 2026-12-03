#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
EXTENSION_DIR="$ROOT_DIR/extension"
VERSION="$(node -p "require('$EXTENSION_DIR/manifest.json').version")"
OUTPUT_DIR="$ROOT_DIR/dist"
OUTPUT_FILE="$OUTPUT_DIR/PlayKeeper-Windows-v${VERSION}.zip"
PACKAGE_FILES=(
  manifest.json
  background.js
  license-config.js
  license-client.js
  god-planner-core.js
  play-keeper-auto-capture.user.js
  play-keeper-god-planner.js
  play-keeper-god-transactions.js
  afk-read-core.js
  afk-read-panel.js
  afk-api-transactions.js
  afk-api-journal.js
  afk-api-activity.js
  "README-v${VERSION}.md"
)

mkdir -p "$OUTPUT_DIR"
rm -f "$OUTPUT_FILE"
(
  cd "$EXTENSION_DIR"
  for package_file in "${PACKAGE_FILES[@]}"; do
    test -f "$package_file"
  done
  zip -q "$OUTPUT_FILE" "${PACKAGE_FILES[@]}"
)

ZIP_ENTRIES="$(unzip -Z1 "$OUTPUT_FILE")"
grep -Fxq 'manifest.json' <<<"$ZIP_ENTRIES"
if grep -Eq '(^|/)tests-|(^|/)TEST-RESULTS-|(^|/)README-v1\.[0-7]\.' <<<"$ZIP_ENTRIES"; then
  echo "Unexpected development-only file in $OUTPUT_FILE" >&2
  exit 1
fi
echo "Created $OUTPUT_FILE"
