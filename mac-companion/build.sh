#!/bin/sh
# SPDX-License-Identifier: LGPL-3.0-only
# Builds build/SkysplitBar.app. Needs only the Xcode Command Line Tools.
set -eu
cd "$(dirname "$0")"

MIN_MACOS=13.0
VERSION=2.16.16
# Apple Silicon and Intel in one binary. Set ARCHS=arm64 or ARCHS=x86_64 for a faster build of one of them.
ARCHS=${ARCHS:-"arm64 x86_64"}
APP=build/SkysplitBar.app
WORK=build/intermediates

rm -rf "$APP" "$WORK"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources" "$WORK"

SLICES=""
for ARCH in $ARCHS; do
    swiftc -O -swift-version 5 -module-name SkysplitBar \
        -target "$ARCH-apple-macos$MIN_MACOS" \
        -framework AppKit -framework SwiftUI -framework ServiceManagement \
        -framework CoreLocation -framework MapKit -framework Network -framework CryptoKit -framework Security -framework SystemConfiguration -framework UserNotifications \
        Sources/Core/*.swift Sources/App/*.swift -o "$WORK/SkysplitBar-$ARCH"
    SLICES="$SLICES $WORK/SkysplitBar-$ARCH"
done
# shellcheck disable=SC2086
lipo -create $SLICES -output "$APP/Contents/MacOS/SkysplitBar"

# The icon is drawn by code, so that no binary has to be kept in the repository.
swiftc -O -swift-version 5 Tools/MakeIcon.swift -o "$WORK/make-icon"
"$WORK/make-icon" "$WORK/AppIcon.iconset"
iconutil --convert icns "$WORK/AppIcon.iconset" --output "$APP/Contents/Resources/AppIcon.icns"

cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleIdentifier</key><string>io.github.brunoalumn.skysplit.mac</string>
    <key>CFBundleName</key><string>Skysplit</string>
    <key>CFBundleDisplayName</key><string>Skysplit</string>
    <key>CFBundleExecutable</key><string>SkysplitBar</string>
    <key>CFBundleIconFile</key><string>AppIcon</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
    <key>CFBundleShortVersionString</key><string>$VERSION</string>
    <key>CFBundleVersion</key><string>$VERSION</string>
    <key>LSMinimumSystemVersion</key><string>$MIN_MACOS</string>
    <key>LSApplicationCategoryType</key><string>public.app-category.weather</string>
    <key>LSUIElement</key><true/>
    <key>NSHighResolutionCapable</key><true/>
    <key>NSBonjourServices</key><array><string>_skysplit-sync._tcp</string></array>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Skysplit syncs your cities and settings with Skysplit on your other devices, when you turn Tailscale Sync on.</string>
    <key>NSLocationUsageDescription</key>
    <string>Skysplit shows the rain radar and the forecasts of the place where you are.</string>
    <key>NSLocationWhenInUseUsageDescription</key>
    <string>Skysplit shows the rain radar and the forecasts of the place where you are.</string>
    <key>NSHumanReadableCopyright</key>
    <string>LGPL-3.0. Weather data by Open-Meteo.com and MET Norway (CC BY 4.0).</string>
</dict>
</plist>
PLIST

plutil -lint "$APP/Contents/Info.plist"
# "-" is an ad-hoc signature. Set CODESIGN_IDENTITY to use a certificate instead: release.sh does.
IDENTITY=${CODESIGN_IDENTITY:--}
if [ "$IDENTITY" = "-" ]; then
    codesign --force --sign - --identifier io.github.brunoalumn.skysplit.mac "$APP"
else
    # What Apple asks for to notarize an app.
    codesign --force --sign "$IDENTITY" --identifier io.github.brunoalumn.skysplit.mac \
        --options runtime --timestamp --entitlements SkysplitBar.entitlements "$APP"
fi
rm -rf "$WORK"
echo "Built $APP ($(lipo -archs "$APP/Contents/MacOS/SkysplitBar"))"
