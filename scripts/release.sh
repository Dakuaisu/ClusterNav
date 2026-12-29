#!/usr/bin/env bash
# Builds the app the way the App Store gets it, and checks the result.
#
#   scripts/release.sh check   # an unsigned Release archive: layout, versions, privacy, sizes
#
# Env: BUILD_NUMBER   (default: the one in project.yml)
#      EXTRA_SETTINGS (more build settings, separated by spaces)
#      RELEASE_DIR    (default: build/release)
#
# Exit 0: passed. Exit 1: the build or a check failed. Exit 2: something needed is missing.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PURPOSES="NSBluetoothAlwaysUsageDescription NSLocationWhenInUseUsageDescription NSLocationAlwaysAndWhenInUseUsageDescription"
OUT="${RELEASE_DIR:-$ROOT/build/release}"
[[ "$OUT" == /* ]] || OUT="$PWD/$OUT"

# Prefer an installed, licence-accepted Xcode without needing `sudo xcode-select`.
XCODE_DEV=/Applications/Xcode.app/Contents/Developer
if [[ -z "${DEVELOPER_DIR:-}" && "$(xcode-select -p)" == *CommandLineTools* ]] \
  && [[ -x "$XCODE_DEV/usr/bin/xcodebuild" ]]; then
  export DEVELOPER_DIR="$XCODE_DEV"
fi

fail() { echo "RELEASE CHECK FAILED: $1" >&2; exit 1; }

expect() {
  [[ "$2" == "$3" ]] || fail "$1 is '$2', expected '$3'"
}

value() { plutil -extract "$2" raw "$1/Info.plist" 2> /dev/null || true; }
list() { plutil -extract "$2" json -o - "$1/Info.plist" 2> /dev/null || true; }
bytes() { stat -f%z "$1"; }

prepare() {
  xcodebuild -showsdks > /dev/null 2>&1 || {
    echo "BLOCKED: full Xcode is not installed/selected (xcode-select -p: $(xcode-select -p))." >&2; exit 2; }
  command -v xcodegen > /dev/null || { echo "BLOCKED: xcodegen missing (brew install xcodegen)" >&2; exit 2; }
  (cd "$ROOT" && xcodegen generate --quiet)
  local changed
  changed="$(cd "$ROOT" && git status --porcelain -- '*.plist' '*.entitlements')"
  [[ -z "$changed" ]] || fail "the generated files are not those of project.yml:"$'\n'"$changed"
}

archive() {
  local archive="$1" log="$2" settings=()
  [[ -z "${BUILD_NUMBER:-}" ]] || settings+=("CURRENT_PROJECT_VERSION=$BUILD_NUMBER")
  # Meant to be split into words.
  # shellcheck disable=SC2206
  [[ -z "${EXTRA_SETTINGS:-}" ]] || settings+=($EXTRA_SETTINGS)
  # An archive left by an earlier run must not pass for this one's.
  rm -rf "$archive"
  echo "building (log: $log)"
  xcodebuild archive -project "$ROOT/ClusterNav.xcodeproj" -scheme ClusterNav -configuration Release \
    -destination 'generic/platform=iOS' -derivedDataPath "$OUT/DerivedData" -archivePath "$archive" \
    CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" DEVELOPMENT_TEAM="" \
    ${settings[@]+"${settings[@]}"} > "$log" 2>&1 || {
      grep -E "error:|Stack dump:|ARCHIVE FAILED" "$log" | head -10 >&2 || true
      fail "the archive did not build, see $log"
    }
}

check_layout() {
  local archive="$1" app="$2" name
  expect "what the archive installs" "$(cd "$archive/Products" && find . -mindepth 2 -maxdepth 2)" "./Applications/ClusterNav.app"
  expect "the list of extensions" "$(ls "$app/PlugIns" | sort | xargs)" "ClusterNavShare.appex ClusterNavWidgets.appex"
  for name in PrivacyInfo.xcprivacy Assets.car LICENSE.md THIRD_PARTY_NOTICES.md; do
    [[ -f "$app/$name" ]] || fail "$name is not in the app"
  done
  [[ -z "$(find "$app" -name '*.debug.dylib')" ]] || fail "the app holds a debug library"
  expect "the number of dSYMs" "$(find "$archive/dSYMs" -mindepth 1 -maxdepth 1 -name '*.dSYM' | wc -l | xargs)" 3
}

check_info() {
  local app="$1" version build bundle key
  expect ITSAppUsesNonExemptEncryption "$(value "$app" ITSAppUsesNonExemptEncryption)" false
  expect UIDeviceFamily "$(list "$app" UIDeviceFamily)" "[1]"
  expect MinimumOSVersion "$(value "$app" MinimumOSVersion)" 17.0
  expect "the icon's name" "$(value "$app" CFBundleIcons.CFBundlePrimaryIcon.CFBundleIconName)" AppIcon
  expect UIBackgroundModes "$(list "$app" UIBackgroundModes)" '["bluetooth-central","bluetooth-peripheral","location","audio"]'
  for key in $PURPOSES; do
    [[ -n "$(value "$app" "$key")" ]] || fail "$key is missing or empty"
  done
  version="$(value "$app" CFBundleShortVersionString)"
  build="$(value "$app" CFBundleVersion)"
  [[ -z "${BUILD_NUMBER:-}" ]] || expect "the build number" "$build" "$BUILD_NUMBER"
  for bundle in "$app" "$app"/PlugIns/*.appex; do
    expect "the version of $(basename "$bundle")" \
      "$(value "$bundle" CFBundleShortVersionString) ($(value "$bundle" CFBundleVersion))" "$version ($build)"
    echo "$(basename "$bundle"): $version ($build)"
  done
}

report() {
  local app="$1" bundle
  echo "date: $(date -u +%Y-%m-%dT%H:%MZ)"
  echo "commit: $(git -C "$ROOT" rev-parse --short HEAD)"
  xcodebuild -version | paste -sd' ' -
  echo "extra settings: ${EXTRA_SETTINGS:-none}"
  echo "app: $(du -sk "$app" | cut -f1) KB"
  for bundle in "$app" "$app"/PlugIns/*.appex; do
    echo "$(basename "$bundle") executable: $(bytes "$bundle/$(value "$bundle" CFBundleExecutable)") bytes"
  done
  echo "Assets.car: $(bytes "$app/Assets.car") bytes"
}

check() {
  local archive="$OUT/check/ClusterNav.xcarchive"
  local app="$archive/Products/Applications/ClusterNav.app"
  prepare
  mkdir -p "$OUT/check"
  archive "$archive" "$OUT/check/archive.log"
  check_layout "$archive" "$app"
  check_info "$app"
  "$ROOT/scripts/privacy-check.sh" app "$app"
  { report "$app"; echo "RELEASE CHECK PASSED"; } | tee "$OUT/check/report.txt"
}

case "${1:-}" in
  check) check ;;
  *) echo "usage: $0 check" >&2; exit 64 ;;
esac
