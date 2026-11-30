#!/usr/bin/env bash
set -euo pipefail
[[ $# == 1 ]] || { echo 'Usage: package-apple-macos.sh /path/to/NearbyIM.app' >&2; exit 2; }
app="$1"
version=$(python3 tools/version.py --field version)
base_version=$(python3 tools/version.py --field base_version)
build=$(python3 tools/version.py --field build_number)
plist="$app/Contents/Info.plist"
test "$(/usr/libexec/PlistBuddy -c 'Print :WOZAI_VERSION' "$plist")" = "$version"
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$plist")" = "$base_version"
test "$(/usr/libexec/PlistBuddy -c 'Print :CFBundleVersion' "$plist")" = "$build"
lipo "$app/Contents/MacOS/NearbyIM" -verify_arch arm64 x86_64
mkdir -p build
nm -g "$app/Contents/MacOS/NearbyIM" > build/macos-symbols.txt
grep -Eq '_nm_mesh_start_lan$' build/macos-symbols.txt
mkdir -p "$app/Contents/Resources/licenses"
cp LICENSE THIRD_PARTY_NOTICES.md "$app/Contents/Resources/licenses/"
cp mesh/THIRD_PARTY.md "$app/Contents/Resources/licenses/MESH-THIRD-PARTY.md"
cp -R mesh/vendor-licenses "$app/Contents/Resources/licenses/mesh"
git rev-parse HEAD > "$app/Contents/Resources/SOURCE_COMMIT.txt"
codesign --force --deep --sign - --entitlements apple/App/NearbyIM.entitlements "$app"
codesign --verify --deep --strict "$app"
destination=build/apple-macos-candidate
mkdir -p "$destination"
codesign -dv "$app" 2> "$destination/macos-signature.txt"
archive="NearbyIM-$version-macos-universal-adhoc.zip"
ditto -c -k --sequesterRsrc --keepParent "$app" "$destination/$archive"
cp "$app/Contents/Resources/SOURCE_COMMIT.txt" "$destination/"
(cd "$destination" && shasum -a 256 "$archive" SOURCE_COMMIT.txt macos-signature.txt > SHA256SUMS.txt)
stat -f 'Product ZIP bytes: %z' "$destination/$archive"
