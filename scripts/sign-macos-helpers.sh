#!/usr/bin/env bash
# Usage: sign-macos-helpers.sh Talon.app entitlements.plist
#
# The Compose plugin signs the .dylib and .jnilib files inside the jars, but
# not an executable without an extension. pty4j ships one, its spawn helper,
# and Apple's notary refuses it: "does not have the hardened runtime enabled".
# Signs it in its jar, then the app again, because that changed the app's
# sealed resources. Needs APPLE_SIGNING_IDENTITY; APPLE_KEYCHAIN is optional.
# ponytail: names the one helper there is. The notary names any new one.
set -euo pipefail
app=$1
entitlements=$(cd "$(dirname "$2")" && pwd)/$(basename "$2")
helper=resources/com/pty4j/native/darwin/pty4j-unix-spawn-helper

sign() {
  codesign --force --timestamp --options runtime \
    --sign "Developer ID Application: $APPLE_SIGNING_IDENTITY" \
    ${APPLE_KEYCHAIN:+--keychain "$APPLE_KEYCHAIN"} "$@"
}

jars=("$app"/Contents/app/pty4j-*.jar)
if [ "${#jars[@]}" -ne 1 ] || [ ! -f "${jars[0]}" ]; then
  echo "expected one pty4j jar in $app, found: ${jars[*]}" >&2
  exit 1
fi
jar=$(cd "$(dirname "${jars[0]}")" && pwd)/$(basename "${jars[0]}")

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
(cd "$tmp" && unzip -q "$jar" "$helper" && sign "$helper" && zip -q "$jar" "$helper")
sign --entitlements "$entitlements" "$app"
codesign --verify --deep --strict "$app"
echo "signed $helper and sealed $app again"
