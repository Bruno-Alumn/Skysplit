#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if ! command -v xcodegen >/dev/null 2>&1; then
  echo "error: xcodegen is required (brew install xcodegen)" >&2
  exit 1
fi

DESTINATION="${1:-platform=iOS Simulator,name=iPhone 18 Pro}"
CONFIGURATION="${2:-Debug}"

echo "Generating Skysplit.xcodeproj via xcodegen..."
xcodegen generate

echo "Building Skysplit ($CONFIGURATION) for $DESTINATION..."
xcodebuild \
  -project Skysplit.xcodeproj \
  -scheme Skysplit \
  -destination "$DESTINATION" \
  -configuration "$CONFIGURATION" \
  CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO \
  build
