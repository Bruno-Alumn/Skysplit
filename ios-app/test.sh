#!/bin/sh
# SPDX-License-Identifier: LGPL-3.0-only
# Runs the unit tests in a simulator. They don't start the app and don't use the network.
set -eu
cd "$(dirname "$0")"

xcodebuild test \
  -project Skysplit.xcodeproj \
  -scheme Skysplit \
  -destination "${1:-platform=iOS Simulator,name=iPhone 18 Pro}" \
  -derivedDataPath "${DERIVED_DATA:-build}" \
  CODE_SIGNING_ALLOWED=NO
