#!/usr/bin/env bash
# Set the app version to today's date, or to an explicit YYYY.MM.DD value.
#
# The Android versionCode is derived from the date by app/build.gradle.kts
# (2026.01.30 -> 20260130), so only versionName is stored in the file.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FILE="$ROOT/app/version.properties"
VERSION="${1:-$(date +%Y.%m.%d)}"

if ! [[ "$VERSION" =~ ^[0-9]{4}\.[0-9]{2}\.[0-9]{2}$ ]]; then
  echo "Usage: $0 [YYYY.MM.DD]" >&2
  exit 1
fi

cat > "$FILE" <<EOF
versionName=$VERSION
EOF

echo "Version set to $VERSION (versionCode ${VERSION//./})"
echo "Updated $FILE"
