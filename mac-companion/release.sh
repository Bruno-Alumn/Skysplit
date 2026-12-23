#!/bin/sh
# SPDX-License-Identifier: LGPL-3.0-only
# Builds the app, signs it with a Developer ID, has it notarized by Apple, and zips it for a GitHub release as
# ../dist/SkysplitBar-macos-v<version>.zip. The app only updates itself to a build that is signed like this one.
#
# The login of notarytool is in the keychain, under NOTARY_PROFILE. To create it:
#   xcrun notarytool store-credentials <profile> --apple-id <Apple ID> --team-id 22R95V8NA5
set -eu
cd "$(dirname "$0")"

TEAM=22R95V8NA5
PROFILE=${NOTARY_PROFILE:-tuckaway-notary}
APP=build/SkysplitBar.app

CODESIGN_IDENTITY=$(security find-identity -v -p codesigning | awk -v team="($TEAM)" '/Developer ID Application/ && index($0, team) { print $2; exit }')
[ -n "$CODESIGN_IDENTITY" ] || { echo "error: no Developer ID certificate of team $TEAM in the keychain" >&2; exit 1; }
export CODESIGN_IDENTITY
./build.sh

UPLOAD=build/notarize.zip
trap 'rm -f "$UPLOAD"' EXIT
rm -f "$UPLOAD"
ditto -c -k --keepParent "$APP" "$UPLOAD"
RESULT=$(xcrun notarytool submit "$UPLOAD" --keychain-profile "$PROFILE" --wait --timeout 1h) || true
echo "$RESULT"
case "$RESULT" in
    *"status: Accepted"*) ;;
    *) echo "error: not notarized. See: xcrun notarytool log <id> --keychain-profile $PROFILE" >&2; exit 1 ;;
esac
xcrun stapler staple "$APP"
spctl --assess --type execute -v "$APP"

VERSION=$(plutil -extract CFBundleShortVersionString raw "$APP/Contents/Info.plist")
ZIP=../dist/SkysplitBar-macos-v$VERSION.zip
mkdir -p ../dist
rm -f "$ZIP"
ditto -c -k --keepParent "$APP" "$ZIP"
echo "Ready: $ZIP"
