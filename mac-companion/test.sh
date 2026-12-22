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
