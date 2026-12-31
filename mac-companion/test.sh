#!/bin/sh
# SPDX-License-Identifier: LGPL-3.0-only
# Builds and runs the unit tests. Needs only the Xcode Command Line Tools.
set -eu
cd "$(dirname "$0")"

mkdir -p build
swiftc -swift-version 5 -parse-as-library -module-name SkysplitTests \
    -target "$(uname -m)-apple-macos13.0" \
    Sources/Core/*.swift Tests/RunTests.swift -o build/RunTests
build/RunTests

swiftc -swift-version 5 -parse-as-library -module-name SkysplitShareCardTests \
    -target "$(uname -m)-apple-macos13.0" \
    -framework AppKit -framework SwiftUI -framework UniformTypeIdentifiers -framework ImageIO \
    Sources/Core/*.swift Sources/App/Theme.swift Sources/App/ShareCardRenderer.swift \
    Tests/ShareCardRendererTests.swift -o build/ShareCardRendererTests
build/ShareCardRendererTests

app_sources=$(ls Sources/App/*.swift | grep -v AppDelegate.swift)
# shellcheck disable=SC2086 # One argument for each file.
swiftc -swift-version 5 -parse-as-library -module-name SkysplitStoreTests \
    -target "$(uname -m)-apple-macos13.0" \
    Sources/Core/*.swift $app_sources Tests/WeatherStoreTests.swift -o build/WeatherStoreTests
build/WeatherStoreTests
